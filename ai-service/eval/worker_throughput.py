"""기억 워커의 처리량·지연·순서를 실제 워커 프로세스로 잰다 (S15P31C109-318, 큰 규모·순차 유입은 -324).

지금까지의 측정은 사용자 1명 기준이었다. 워커 컨테이너 1개는 작업을 한 번에 하나씩 처리하므로 사용자가 늘면 큐가 쌓인다.
설계는 `FOR UPDATE SKIP LOCKED`로 워커 여러 개가 서로 다른 작업을 집게 돼 있다. 이 도구는 가짜 사용자의 작업을 큐에 넣고
진짜 워커 프로세스(`python -m app.memory.jobs`)를 n개 띄워 처리시키면서 작업 행을 읽어 숫자를 남긴다.

넣는 방식 둘
  한꺼번에(기본): 사용자 U명 × 메시지 M개를 모두 넣어 두고 한 번에 푼다. "밀렸을 때 얼마나 빨리 비우나"(처리량)를 본다.
  순차 유입(--arrival 시간당건수): 정해진 평균 속도로 --duration초 동안 작업을 하나씩 계속 넣는다. 실제 서비스처럼 사용자들이
      제각각 말하는 상황이다. 간격은 불규칙하게(평균만 맞춘 무작위 간격, --seed로 고정) 만든다. "평소에 기억 반영까지 몇 초
      걸리나", "이 속도를 워커 n개가 감당하나(밀린 작업이 계속 늘지 않나)"를 본다.

재는 것
  1. 처리량: 완료 건수 ÷ 걸린 시간 → 시간당 건수(한꺼번에 방식).
  2. 지연: 큐에 들어간 뒤 완료까지(대기 + 처리)의 중앙값·p95·최대.
  3. 밀린 작업 수: 1초(한꺼번에는 --poll)마다 센 registered·queued·retry·running 합계의 평균·최대(순차 유입).
  4. 순서: 같은 사용자×캐릭터 안에서 메시지 번호 순서대로 끝났는가, 같은 범위의 두 작업이 동시에 돈 적이 있는가,
     한 작업을 두 번 집은 적이 있는가(attempts > 1).
  5. 호출 수: 작업 1건당 게이트·추출·임베딩 호출 수와 토큰(작업 행의 result.usage). 호출 실패 종류(예: http_429).
  6. DB 연결 수: 측정 중 이 DB에 붙은 연결의 최댓값(pg_stat_activity)과 max_connections.

모델 호출 방식 둘
  가짜 GMS(기본): 이 도구가 127.0.0.1에 가짜 GMS를 띄우고 워커의 게이트·추출·임베딩 주소를 그쪽으로 돌린다. 가짜는 정해진
      시간(기본 게이트 1.9초·추출 4.4초·임베딩 0.5초, 2026-10-30·11-09 실측 평균)만큼 기다린 뒤 정해진 답을 준다.
      비용 0. 호출 시간이 고정이라 워커 수·유입 속도만의 효과를 본다. GMS 자체의 동시 호출 한도는 못 본다.
  --real: 워커가 .env의 실제 GMS를 부른다. 유료다(100건 × 워커 3종, 11-10 실측 입력 25만·출력 1.4만 토큰).

글 구성(--mix)
  default: 32%는 기억할 내용(취향·신상·일정), 68%는 잡담(운영 11-06 게이트 "아니오" 비율). 모든 작업이 게이트를 한 번 부른다.
  rule: 전부 "ㅋㅋㅋ". 0단계 규칙에서 끝나 모델을 부르지 않는다. 큐와 DB만의 속도(작업 집기·상태 기록)를 볼 때 쓴다.

시작을 맞추는 방법(한꺼번에): 작업을 registered(워커가 집지 않는 상태)로 넣고, 워커가 모두 뜬 것을 로그로 확인한 뒤 한 번에
queued로 바꾼다. 그 순간이 0초다. 워커는 2초마다 큐를 보므로 처음 최대 2초는 시작 차이가 섞인다.

실행 (ai-service 폴더, 로컬 DB만. FastAPI·Spring 불필요):

    python eval/worker_throughput.py --scale 0.1                       # 가짜 GMS, 대기 1/10. 도구 점검용(약 2분)
    python eval/worker_throughput.py                                   # 가짜 GMS, 워커 1·2·3개, 100건. 약 14분
    python eval/worker_throughput.py --real                            # 실제 GMS(유료). 약 10분
    python eval/worker_throughput.py --arrival 1000 --workers 2 --users 1000 --duration 300 --tag a1000-w2
    python eval/worker_throughput.py --mix rule --users 10000 --messages 2 --workers 1 --tag rule-10000

테스트 사용자 번호(기본 9101부터 연속)는 ai 스키마에서만 쓰는 가짜 번호다. 회차마다 그 번호의 작업·기억을 지우고 다시 넣는다.
결과: 표준 출력(markdown 표) + `eval/results/worker-throughput-<날짜>-<fake|real>[-태그].json`(git 제외) + 워커 로그 `.log`(git 제외).
"""

from __future__ import annotations

import argparse
import json
import os
import random
import re
import subprocess
import sys
import threading
import time
from collections import Counter, defaultdict
from datetime import date, datetime, timedelta, timezone
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path

from sqlalchemy import create_engine, text
from sqlalchemy.orm import Session

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT))

os.environ["MEMORY_TIMING_FILE"] = ""  # 이 도구의 작업 등록이 지연 측정 기록(-238)에 섞이지 않게

from app.core.config import get_settings  # noqa: E402
from app.memory import jobs  # noqa: E402
from app.memory.models import EMBEDDING_DIMENSIONS  # noqa: E402
from app.memory.schemas import ExtractionInput, SourceMessage  # noqa: E402
from eval.run_eval import is_local_database  # noqa: E402

RESULTS_DIR = ROOT / "eval" / "results"
WORKER_READY_LINE = "기억 워커 시작"
BACKLOG_STATUSES = ("registered", "queued", "retry", "running")
TRACK_ROWS_LIMIT = 500  # 이보다 많으면 작업별 "집은 시각"은 따라가지 않는다(읽기 부담이 측정을 흔든다)
SCOPE = "user_id BETWEEN :lo AND :hi"

# 기억할 내용이 있는 글(게이트 "예" 기대)과 잡담(게이트 "아니오" 기대). 실제 GMS에서는 게이트가 스스로 판정한다.
MEMORY_TEXTS = [
    "나 매운 건 잘 못 먹는데 순한 로제 떡볶이는 좋아해.",
    "나 고양이 두 마리 키워. 이름은 콩이랑 보리야.",
    "나 요즘 판교에 있는 회사 다니고 있어.",
    "다음 주 토요일 오후 3시에 친구 결혼식 가야 해.",
    "나 커피는 못 마시고 녹차만 마셔.",
    "11월 20일 오전 10시에 치과 예약했어.",
    "우리 집은 수원이야.",
    "나 민트초코는 진짜 싫어해.",
]
CHAT_TEXTS = [
    "오늘 날씨 진짜 좋다.",
    "지금 뭐 하고 있었어?",
    "심심해.",
    "오늘은 좀 피곤하네.",
    "그건 좀 웃기다 ㅋㅋ",
    "이제 자야겠다. 잘 자.",
    "좋은 아침이야.",
    "배고프다.",
    "고마워.",
    "오늘 하루 어땠어?",
]
RULE_TEXT = "ㅋㅋㅋ"  # 0단계 규칙에서 끝난다. 모델 호출 없음
# 25건마다 8건(32%)이 기억할 글이다. 사용자·순서에 고르게 퍼지도록 3칸 간격으로 둔다.
MEMORY_SLOTS = {0, 3, 6, 9, 12, 15, 18, 21}


def message_text(index: int, mix: str = "default") -> tuple[str, bool]:
    """작업 순번 → (글, 기억할 글인가). 회차가 달라도 같은 순번은 같은 글이다."""
    if mix == "rule":
        return RULE_TEXT, False
    if index % 25 in MEMORY_SLOTS:
        return MEMORY_TEXTS[index % len(MEMORY_TEXTS)], True
    return CHAT_TEXTS[index % len(CHAT_TEXTS)], False


# ---------------------------------------------------------------------------
# 가짜 GMS: 정해진 시간만큼 기다렸다가 워커가 받아들이는 모양의 답을 준다
# ---------------------------------------------------------------------------

_CURRENT_MESSAGE = re.compile(r"\(message_id (\d+)\)\n(.*)\Z", re.DOTALL)


class FakeGms:
    """게이트(OpenAI Chat Completions)·추출(Anthropic Messages)·임베딩(/embeddings) 세 주소를 흉내 낸다.

    호출 수와 동시에 처리 중이던 요청의 최댓값을 센다. 임베딩은 워커가 저장할 때도 부르는데 작업 행에는 안 남으므로
    가짜 쪽에서 센 값이 정확한 호출 수다.
    """

    def __init__(self, gate_delay: float, extract_delay: float, embed_delay: float) -> None:
        self.delays = {"gate": gate_delay, "extract": extract_delay, "embedding": embed_delay}
        self._lock = threading.Lock()
        self.calls: Counter[str] = Counter()
        self._in_flight = 0
        self.peak_in_flight = 0
        self._vector = [1.0] + [0.0] * (EMBEDDING_DIMENSIONS - 1)
        fake = self

        class Handler(BaseHTTPRequestHandler):
            def log_message(self, *args) -> None:  # 요청마다 찍히는 기본 로그를 끈다
                return

            def do_POST(self) -> None:  # noqa: N802  http.server가 정한 이름
                length = int(self.headers.get("Content-Length") or 0)
                try:
                    body = json.loads(self.rfile.read(length) or b"{}")
                    kind, reply = fake.answer(self.path, body)
                except Exception as exc:  # noqa: BLE001  가짜가 틀리면 워커가 실패로 적고 드러난다
                    self._send(500, {"error": f"{type(exc).__name__}: {exc}"})
                    return
                if kind is None:
                    self._send(404, {"error": f"모르는 주소: {self.path}"})
                    return
                with fake._lock:
                    fake.calls[kind] += 1
                    fake._in_flight += 1
                    fake.peak_in_flight = max(fake.peak_in_flight, fake._in_flight)
                try:
                    time.sleep(fake.delays[kind])
                finally:
                    with fake._lock:
                        fake._in_flight -= 1
                self._send(200, reply)

            def _send(self, status: int, payload: dict) -> None:
                data = json.dumps(payload, ensure_ascii=False).encode("utf-8")
                self.send_response(status)
                self.send_header("Content-Type", "application/json")
                self.send_header("Content-Length", str(len(data)))
                self.end_headers()
                self.wfile.write(data)

        class Server(ThreadingHTTPServer):
            # 기본 대기열은 5라서 워커 20개가 한꺼번에 붙으면 연결이 밀려 시간 초과가 난다(-324 1만 건 측정에서 3건).
            request_queue_size = 256
            daemon_threads = True

        self._server = Server(("127.0.0.1", 0), Handler)
        self.base_url = f"http://127.0.0.1:{self._server.server_address[1]}"
        threading.Thread(target=self._server.serve_forever, daemon=True).start()

    def answer(self, path: str, body: dict) -> tuple[str | None, dict]:
        if path.endswith("/chat/completions"):
            user = body["messages"][-1]["content"]
            verdict = "예" if any(sample in user for sample in MEMORY_TEXTS) else "아니오"
            return "gate", {
                "model": "fake-gate",
                "choices": [{"message": {"content": verdict}, "finish_reason": "stop"}],
                "usage": {"prompt_tokens": 300, "completion_tokens": 4},
            }
        if path.endswith("/messages"):
            found = _CURRENT_MESSAGE.search(body["messages"][-1]["content"])
            message_id, quote = (found.group(1), found.group(2).strip()) if found else ("0", "테스트")
            candidate = {
                "action": "create", "kind": "preference",
                "content": f"사용자는 처리량 측정용 기억(메시지 {message_id})을 말함: {quote}"[:200],
                "event_key": "test:throughput", "event_date": None, "event_time": None, "target_event_id": None,
                "changed_fields": [], "evidence": [{"role": "user", "quote": quote}],
                "confidence": 0.9, "needs_review": False, "review_reason": None,
            }
            return "extract", {
                "type": "message", "role": "assistant", "model": "fake-extract", "stop_reason": "end_turn",
                "content": [{"type": "text", "text": json.dumps({"candidates": [candidate]}, ensure_ascii=False)}],
                "usage": {"input_tokens": 1850, "output_tokens": 210},
            }
        if path.endswith("/embeddings"):
            inputs = body.get("input") or []
            return "embedding", {"data": [{"index": i, "embedding": self._vector} for i in range(len(inputs))]}
        return None, {}

    def reset(self) -> None:
        with self._lock:
            self.calls.clear()
            self.peak_in_flight = 0

    def worker_env(self) -> dict[str, str]:
        """워커가 실제 GMS 대신 이 가짜를 부르게 하는 환경변수. 실제 키는 넘기지 않는다."""
        return {
            "GMS_API_KEY": "fake-local-key",
            "MEMORY_GATE_MODEL": "fake-gate",
            "MEMORY_GATE_CHAT_URL": f"{self.base_url}/v1/chat/completions",
            "MEMORY_GATE_PROTOCOL": "openai",
            "MEMORY_EXTRACT_MODEL": "fake-extract",
            "MEMORY_EXTRACT_CHAT_URL": f"{self.base_url}/v1/messages",
            "MEMORY_EXTRACT_PROTOCOL": "anthropic",
            "EMBEDDING_URL": f"{self.base_url}/v1/embeddings",
            "NO_PROXY": "127.0.0.1,localhost",
        }

    def close(self) -> None:
        self._server.shutdown()


# ---------------------------------------------------------------------------
# 준비: 테스트 행 지우기, 작업 넣기, 워커 띄우기
# ---------------------------------------------------------------------------


def clean_test_rows(session: Session, lo: int, hi: int) -> None:
    """테스트 사용자 번호 범위의 작업·기억만 지운다. 다른 사용자는 건드리지 않는다."""
    params = {"lo": lo, "hi": hi}
    session.execute(
        text(f"DELETE FROM ai.memory_versions WHERE event_id IN (SELECT id FROM ai.memory_events WHERE {SCOPE})"), params
    )
    session.execute(text(f"DELETE FROM ai.memory_events WHERE {SCOPE}"), params)
    session.execute(text(f"DELETE FROM ai.memory_jobs WHERE {SCOPE}"), params)
    session.commit()


def _input(user_id: int, character_id: int, message_id: int, body: str) -> ExtractionInput:
    return ExtractionInput(
        user_id=user_id,
        character_id=character_id,
        message=SourceMessage(message_id=message_id, text=body, at=datetime.now(timezone.utc)),
    )


def seed_jobs(session: Session, user_ids: list[int], character_id: int, messages: int, mix: str) -> int:
    """사용자마다 메시지 101, 102, …를 registered로 넣는다. 넣는 순서는 사용자를 돌아가며(여러 사람이 섞여 말하는 모양)."""
    index = 0
    for turn in range(messages):
        for user_id in user_ids:
            jobs.register_job(session, _input(user_id, character_id, 101 + turn, message_text(index, mix)[0]))
            index += 1
            if index % 2000 == 0:
                print(f"  작업 {index}건 넣음", flush=True)
    return index


class Feeder:
    """순차 유입: 평균 속도에 맞춘 불규칙한 간격으로 작업을 하나씩 큐에 넣는다(등록 → 바로 queued).

    사용자는 무작위로 고르고 그 사용자의 다음 메시지 번호를 쓴다. 넣은 시각(이 PC 시계)을 작업별로 기억해 지연 계산에 쓴다.
    예정 시각보다 늦게 넣은 최대 시간(max_lag)이 크면 이 도구가 유입 속도를 못 따라간 것이다.
    """

    def __init__(self, session: Session, user_ids: list[int], character_id: int, per_hour: float, duration: float,
                 seed: int, mix: str) -> None:
        self._session = session
        self._user_ids = user_ids
        self._character_id = character_id
        self._mix = mix
        self._rng = random.Random(seed)
        self.duration = duration
        self.times: list[float] = []
        at = 0.0
        while True:
            at += self._rng.expovariate(per_hour / 3600.0)
            if at >= duration:
                break
            self.times.append(at)
        self._next_message: dict[int, int] = defaultdict(lambda: 101)
        self.queued_at: dict[int, datetime] = {}
        self.index = 0
        self.max_lag = 0.0
        self._origin: float | None = None

    def __call__(self, elapsed: float) -> bool:
        """지금까지 들어왔어야 할 작업을 넣는다. 모두 넣었으면 True."""
        if self._origin is None:
            self._origin = time.monotonic() - elapsed
        while self.index < len(self.times) and self.times[self.index] <= time.monotonic() - self._origin:
            user_id = self._rng.choice(self._user_ids)
            message_id = self._next_message[user_id]
            self._next_message[user_id] += 1
            body = message_text(self.index, self._mix)[0]
            job = jobs.register_job(self._session, _input(user_id, self._character_id, message_id, body))
            jobs.mark_queued(self._session, job.id)
            self.queued_at[job.id] = datetime.now(timezone.utc)
            self.max_lag = max(self.max_lag, time.monotonic() - self._origin - self.times[self.index])
            self.index += 1
        return self.index >= len(self.times)


def start_workers(count: int, env: dict[str, str], stamp: str) -> tuple[list[subprocess.Popen], list, list[Path]]:
    procs, handles, paths = [], [], []
    for number in range(1, count + 1):
        path = RESULTS_DIR / f"worker-throughput-{stamp}-w{count}-{number}.log"
        handle = path.open("w", encoding="utf-8")
        procs.append(
            subprocess.Popen([sys.executable, "-m", "app.memory.jobs"], cwd=ROOT, env=env, stdout=handle, stderr=subprocess.STDOUT)
        )
        handles.append(handle)
        paths.append(path)
    return procs, handles, paths


def wait_workers_ready(procs: list[subprocess.Popen], paths: list[Path], timeout: float = 120.0) -> None:
    """모든 워커 로그에 시작 문구가 찍힐 때까지 기다린다. 먼저 죽거나 시간이 넘으면 오류."""
    deadline = time.monotonic() + timeout
    while time.monotonic() < deadline:
        for proc in procs:
            if proc.poll() is not None:
                raise RuntimeError(f"워커(pid {proc.pid})가 시작하다 끝났다(exit {proc.returncode}). 로그: {paths[0].parent}")
        if all(WORKER_READY_LINE in path.read_text(encoding="utf-8", errors="ignore") for path in paths):
            return
        time.sleep(0.2)
    raise RuntimeError(f"{timeout:.0f}초 안에 워커 {len(procs)}개가 뜨지 않았다.")


def stop_workers(procs: list[subprocess.Popen], handles: list) -> None:
    for proc in procs:
        proc.terminate()
    for proc in procs:
        try:
            proc.wait(timeout=10)
        except subprocess.TimeoutExpired:
            proc.kill()
    for handle in handles:
        handle.close()


# ---------------------------------------------------------------------------
# 관찰: 일정 간격으로 상태별 건수를 읽어 밀린 작업 수·동시 실행 수·DB 연결 수를 남긴다
# ---------------------------------------------------------------------------


def release_jobs(session: Session, lo: int, hi: int) -> datetime:
    """registered → queued를 한 번에. 돌려주는 시각이 측정의 0초다(워커가 적는 updated_at과 같은 PC 시계)."""
    session.execute(
        text(f"UPDATE ai.memory_jobs SET status = 'queued', updated_at = now() WHERE {SCOPE} AND status = 'registered'"),
        {"lo": lo, "hi": hi},
    )
    session.commit()
    return datetime.now(timezone.utc)


def watch(session: Session, lo: int, hi: int, procs: list[subprocess.Popen], *, poll: float, timeout: float,
          track_rows: bool, feeder: Feeder | None = None) -> dict:
    """끝날 때까지 지켜본다. feeder가 있으면 매번 먼저 불러 작업을 넣게 한다(순차 유입).

    끝나는 조건: (넣을 것을 다 넣었고) 밀린 작업이 0. failed는 밀린 작업으로 세지 않는다.
    """
    params = {"lo": lo, "hi": hi}
    claimed_at: dict[int, datetime] = {}
    series: list[tuple[float, int, int]] = []  # (초, 밀린 작업 수, running 수)
    peak_running = peak_scope_running = peak_connections = 0
    started = time.monotonic()
    last_sample = last_conn = last_print = -1e9
    timed_out = False
    feed_done_at: float | None = None

    while True:
        elapsed = time.monotonic() - started
        feeding_done = True if feeder is None else feeder(elapsed)
        if feeding_done and feed_done_at is None:
            feed_done_at = time.monotonic() - started

        if elapsed - last_sample >= poll:
            last_sample = elapsed
            counts = dict(
                session.execute(text(f"SELECT status, count(*) FROM ai.memory_jobs WHERE {SCOPE} GROUP BY status"), params).all()
            )
            scope_running = session.scalar(
                text(
                    f"SELECT coalesce(max(c), 0) FROM (SELECT count(*) AS c FROM ai.memory_jobs "
                    f"WHERE status = 'running' AND {SCOPE} GROUP BY user_id, character_id) s"
                ),
                params,
            )
            if track_rows:
                for job_id, updated_at in session.execute(
                    text(f"SELECT id, updated_at FROM ai.memory_jobs WHERE status = 'running' AND {SCOPE}"), params
                ).all():
                    claimed_at[job_id] = updated_at  # 다시 집히면 마지막으로 집은 시각
            if elapsed - last_conn >= 2.0:
                connections = session.scalar(
                    text("SELECT count(*) FROM pg_stat_activity WHERE datname = current_database() AND pid <> pg_backend_pid()")
                )
                peak_connections = max(peak_connections, connections or 0)
                last_conn = elapsed
            session.rollback()  # 읽기 트랜잭션을 닫아 다음 읽기가 새 상태를 보게

            backlog = sum(counts.get(status, 0) for status in BACKLOG_STATUSES)
            running = counts.get("running", 0)
            series.append((round(elapsed, 1), backlog, running))
            peak_running = max(peak_running, running)
            peak_scope_running = max(peak_scope_running, scope_running or 0)
            if elapsed - last_print >= 15.0:
                print(f"  {elapsed:5.0f}s  밀린 작업 {backlog}, 끝난 작업 {counts.get('done', 0)}", flush=True)
                last_print = elapsed
            if feeding_done and backlog == 0:
                break

        if elapsed > timeout:
            print(f"!! {timeout:.0f}초 안에 끝나지 않았다. 지금까지의 결과만 남긴다.", file=sys.stderr)
            timed_out = True
            break
        if all(proc.poll() is not None for proc in procs):
            print("!! 워커가 모두 먼저 끝났다. 로그를 확인하라.", file=sys.stderr)
            timed_out = True
            break
        time.sleep(0.02 if feeder is not None else poll)

    return {
        "claimed_at": claimed_at,
        "series": series,
        "peak_running": peak_running,
        "peak_scope_running": peak_scope_running,
        "peak_connections": peak_connections,
        "timed_out": timed_out,
        "feed_done_at": feed_done_at,
        "elapsed": time.monotonic() - started,
    }


# ---------------------------------------------------------------------------
# 집계
# ---------------------------------------------------------------------------


def percentile(values: list[float], q: float) -> float | None:
    """선형 보간 분위수. 값이 없으면 None."""
    if not values:
        return None
    ordered = sorted(values)
    position = (len(ordered) - 1) * q
    low = int(position)
    high = min(low + 1, len(ordered) - 1)
    return ordered[low] + (ordered[high] - ordered[low]) * (position - low)


def summarize(session: Session, lo: int, hi: int, t0: datetime, queued_at: dict[int, datetime], watched: dict, workers: int) -> dict:
    """작업 행을 읽어 회차 요약을 만든다. 작업별 큐에 들어간 시각은 queued_at에 있으면 그 값, 없으면 t0(한꺼번에)."""
    params = {"lo": lo, "hi": hi}
    rows = session.execute(
        text(f"SELECT id, user_id, source_message_id, status, attempts, updated_at, result FROM ai.memory_jobs WHERE {SCOPE}"),
        params,
    ).all()

    done_seconds: list[float] = []  # 큐에 넣은 뒤 완료까지
    service_seconds: list[float] = []  # 집은 뒤 완료까지(관찰 간격 안에 끝난 작업은 집은 시각을 못 봐서 빠진다)
    statuses: Counter[str] = Counter()
    stages: Counter[str] = Counter()
    calls: Counter[str] = Counter()
    errors: Counter[str] = Counter()
    call_ms: dict[str, list[float]] = defaultdict(list)
    tokens = {"prompt": 0, "completion": 0}
    retried = 0
    last_done: datetime | None = None
    done_at_by_scope: dict[int, list[tuple[int, datetime]]] = defaultdict(list)

    for job_id, user_id, message_id, status, attempts, updated_at, result in rows:
        statuses[status] += 1
        retried += attempts > 1
        result = result or {}
        if result.get("error"):
            errors[f"작업 실패:{result['error']}"] += 1
        if status != "done":
            continue
        done_seconds.append((updated_at - queued_at.get(job_id, t0)).total_seconds())
        last_done = updated_at if last_done is None else max(last_done, updated_at)
        claimed = watched["claimed_at"].get(job_id)
        if claimed is not None:
            service_seconds.append((updated_at - claimed).total_seconds())
        done_at_by_scope[user_id].append((message_id, updated_at))
        stages[result.get("stage") or result.get("skipped") or "(없음)"] += 1
        for call in result.get("usage") or []:
            calls[call["stage"]] += 1
            if call.get("ok", True):
                call_ms[call["stage"]].append(call["elapsed_ms"])
            else:
                errors[f"{call['stage']}:{call.get('error')}"] += 1
            tokens["prompt"] += call.get("prompt_tokens") or 0
            tokens["completion"] += call.get("completion_tokens") or 0

    out_of_order = 0
    for finished in done_at_by_scope.values():
        finished.sort()  # 메시지 번호순
        out_of_order += sum(1 for (_, earlier), (_, later) in zip(finished, finished[1:]) if later < earlier)

    saved, with_vector = session.execute(
        text(
            "SELECT count(*), count(v.embedding) FROM ai.memory_versions v JOIN ai.memory_events e ON e.id = v.event_id "
            f"WHERE e.{SCOPE}"
        ),
        params,
    ).one()
    session.rollback()

    wall = (last_done - t0).total_seconds() if last_done else None
    done = statuses["done"]
    return {
        "workers": workers,
        "jobs": len(rows),
        "done": done,
        "users_seen": len(done_at_by_scope),
        "statuses": dict(statuses),
        "wall_seconds": wall,
        "per_hour": done / wall * 3600 if wall else None,
        "done_p50": percentile(done_seconds, 0.5),
        "done_p95": percentile(done_seconds, 0.95),
        "done_max": max(done_seconds) if done_seconds else None,
        "service_p50": percentile(service_seconds, 0.5),
        "service_p95": percentile(service_seconds, 0.95),
        "service_seen": len(service_seconds),
        "out_of_order": out_of_order,
        "peak_scope_running": watched["peak_scope_running"],
        "peak_running": watched["peak_running"],
        "retried": retried,
        "stages": dict(stages),
        "calls": dict(calls),
        "call_ms_p50": {stage: percentile(values, 0.5) for stage, values in call_ms.items()},
        "call_ms_p95": {stage: percentile(values, 0.95) for stage, values in call_ms.items()},
        "errors": dict(errors),
        "tokens": tokens,
        "saved_versions": saved,
        "saved_with_vector": with_vector,
        "peak_connections": watched["peak_connections"],
        "timed_out": watched["timed_out"],
    }


def arrival_stats(rows_done_in_window: int, watched: dict, feeder: Feeder, per_hour: float) -> dict:
    """순차 유입 회차의 밀린 작업 수 요약. 유입 구간(0 ~ duration초) 안의 표본만 평균·최대에 쓴다."""
    window = [(t, backlog) for t, backlog, _ in watched["series"] if t <= feeder.duration]
    half = feeder.duration / 2
    first = [backlog for t, backlog in window if t <= half]
    second = [backlog for t, backlog in window if t > half]
    return {
        "arrival_per_hour": per_hour,
        "duration": feeder.duration,
        "fed": feeder.index,
        "fed_per_hour": feeder.index / feeder.duration * 3600,
        "feeder_max_lag": feeder.max_lag,
        "backlog_mean": sum(b for _, b in window) / len(window) if window else None,
        "backlog_max": max((b for _, b in window), default=None),
        "backlog_first_half": sum(first) / len(first) if first else None,
        "backlog_second_half": sum(second) / len(second) if second else None,
        "backlog_at_end": window[-1][1] if window else None,
        "drain_seconds": watched["elapsed"] - (watched["feed_done_at"] or feeder.duration),
        "done_in_window": rows_done_in_window,
        "series": watched["series"],
    }


# ---------------------------------------------------------------------------
# 출력
# ---------------------------------------------------------------------------


def _num(value: float | None, digits: int = 1, unit: str = "") -> str:
    return "-" if value is None else f"{value:,.{digits}f}{unit}"


def render(rounds: list[dict], args, mode: str, delays: dict[str, float] | None, max_connections: str) -> str:
    arrival = args.arrival is not None
    lines = [f"## 워커 처리량 측정 ({date.today().isoformat()}, {'가짜 GMS' if mode == 'fake' else '실제 GMS'}"
             f"{', 순차 유입' if arrival else ', 한꺼번에'}{', 글 구성 ' + args.mix if args.mix != 'default' else ''})", ""]
    if arrival:
        lines.append(f"시간당 평균 {args.arrival:,.0f}건 속도로 {args.duration:.0f}초 동안 사용자 {args.users}명 중 무작위로 골라 "
                     f"작업을 하나씩 넣는다(간격은 불규칙, seed {args.seed}). 넣기가 끝나면 밀린 작업이 0이 될 때까지 기다린다.")
    else:
        total = args.users * args.messages
        lines.append(f"작업 묶음: 사용자 {args.users}명 × 메시지 {args.messages}개 = {total:,}건. 한꺼번에 큐에 넣고 다 끝날 때까지 잰다.")
    if delays is not None:
        lines.append(
            f"가짜 GMS 대기 시간: 게이트 {delays['gate']:.2f}s · 추출 {delays['extract']:.2f}s · 임베딩 {delays['embedding']:.2f}s (고정값)."
        )

    if arrival:
        lines += [
            "", "### 유입과 지연", "",
            "| 워커 | 넣은 작업 (실제 시간당) | 완료 | 반영까지 중앙값 | p95 | 최대 | 밀린 작업 평균 | 최대 | 앞 절반 → 뒤 절반 평균 | 유입 끝 시점 | 남은 것 비우는 데 |",
            "| ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | --- | ---: | ---: |",
        ]
        for r in rounds:
            a = r["arrival"]
            lines.append(
                f"| {r['workers']} | {a['fed']:,} ({a['fed_per_hour']:,.0f}) | {r['done']:,}/{r['jobs']:,}{' (시간 초과)' if r['timed_out'] else ''} | "
                f"{_num(r['done_p50'], 1, 's')} | {_num(r['done_p95'], 1, 's')} | {_num(r['done_max'], 1, 's')} | "
                f"{_num(a['backlog_mean'], 1)} | {_num(a['backlog_max'], 0)} | {_num(a['backlog_first_half'], 1)} → {_num(a['backlog_second_half'], 1)} | "
                f"{_num(a['backlog_at_end'], 0)} | {_num(a['drain_seconds'], 0, 's')} |"
            )
        lines += ["", "뒤 절반의 밀린 작업 평균이 앞 절반보다 뚜렷이 크면 그 속도는 워커가 감당하지 못해 줄이 계속 길어지는 것이다.",
                  f"도구가 예정 시각보다 늦게 넣은 최대 시간: {max(r['arrival']['feeder_max_lag'] for r in rounds):.2f}s."]
    else:
        base = next((r["per_hour"] for r in rounds if r["workers"] == 1), None)
        lines += [
            "", "### 처리량과 지연", "",
            "| 워커 | 완료 | 걸린 시간 | 시간당 처리량 | 1개 대비 | 완료까지 중앙값 | p95 | 최대 | 작업 1건 처리 중앙값 (p95) |",
            "| ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |",
        ]
        for r in rounds:
            ratio = f"{r['per_hour'] / base:.2f}배" if base and r["per_hour"] else "-"
            service = f"{_num(r['service_p50'], 1, 's')} ({_num(r['service_p95'], 1, 's')})"
            lines.append(
                f"| {r['workers']} | {r['done']:,}/{r['jobs']:,}{' (시간 초과)' if r['timed_out'] else ''} | {_num(r['wall_seconds'], 0, 's')} | "
                f"{_num(r['per_hour'], 0, '건')} | {ratio} | {_num(r['done_p50'], 0, 's')} | {_num(r['done_p95'], 0, 's')} | "
                f"{_num(r['done_max'], 0, 's')} | {service} |"
            )

    lines += [
        "", "### 순서와 중복", "",
        "| 워커 | 같은 사용자 안 순서 어긋남 | 같은 사용자 동시 실행 최대 | 전체 동시 실행 최대 | 두 번 이상 집힌 작업 | done이 아닌 작업 |",
        "| ---: | ---: | ---: | ---: | ---: | ---: |",
    ]
    for r in rounds:
        lines.append(
            f"| {r['workers']} | {r['out_of_order']} | {r['peak_scope_running']} | {r['peak_running']} | {r['retried']} | {r['jobs'] - r['done']} |"
        )

    lines += [
        "", "### 호출 수와 토큰 (작업 행의 result.usage 기준)", "",
        "| 워커 | 끝난 단계 (rule / gate / extract) | 게이트 호출 | 추출 호출 | 후보용 임베딩 | 저장된 기억 (벡터 있음) | 입력 토큰 | 출력 토큰 |",
        "| ---: | --- | ---: | ---: | ---: | ---: | ---: | ---: |",
    ]
    for r in rounds:
        lines.append(
            f"| {r['workers']} | {r['stages'].get('rule', 0):,} / {r['stages'].get('gate', 0):,} / {r['stages'].get('extract', 0):,} | "
            f"{r['calls'].get('gate', 0):,} | {r['calls'].get('extract', 0):,} | {r['calls'].get('embedding', 0):,} | "
            f"{r['saved_versions']:,} ({r['saved_with_vector']:,}) | {r['tokens']['prompt']:,} | {r['tokens']['completion']:,} |"
        )

    lines += [
        "", "### 호출 1회 시간(ms) 중앙값 (p95)과 실패", "",
        "| 워커 | 게이트 | 추출 | 실패 종류 |",
        "| ---: | ---: | ---: | --- |",
    ]
    for r in rounds:
        cells = [
            f"{_num(r['call_ms_p50'].get(stage), 0)} ({_num(r['call_ms_p95'].get(stage), 0)})" for stage in ("gate", "extract")
        ]
        failures = ", ".join(f"{kind} {count}" for kind, count in sorted(r["errors"].items())) or "없음"
        lines.append(f"| {r['workers']} | {cells[0]} | {cells[1]} | {failures} |")

    lines += ["", "### DB 연결 수", "", f"max_connections = {max_connections}", "",
              "| 워커 | 측정 중 이 DB에 붙은 연결 최대 (이 도구의 1개 제외) |", "| ---: | ---: |"]
    for r in rounds:
        lines.append(f"| {r['workers']} | {r['peak_connections']} |")
    if any("fake" in r for r in rounds):
        lines += ["", "### 가짜 GMS가 센 호출 수 (저장할 때의 임베딩 포함)", "",
                  "| 워커 | 게이트 | 추출 | 임베딩 | 동시에 처리 중이던 요청 최대 |", "| ---: | ---: | ---: | ---: | ---: |"]
        for r in rounds:
            f = r["fake"]
            lines.append(f"| {r['workers']} | {f['gate']:,} | {f['extract']:,} | {f['embedding']:,} | {f['peak_in_flight']} |")
    return "\n".join(lines)


# ---------------------------------------------------------------------------
# main
# ---------------------------------------------------------------------------


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("--workers", default="1,2,3", help="띄울 워커 수 목록. 쉼표로 구분")
    parser.add_argument("--users", type=int, default=20, help="테스트 사용자 수")
    parser.add_argument("--messages", type=int, default=5, help="사용자당 메시지 수(한꺼번에 방식)")
    parser.add_argument("--arrival", type=float, default=None, help="순차 유입: 시간당 평균 작업 수. 주면 --messages는 쓰지 않는다")
    parser.add_argument("--duration", type=float, default=300.0, help="순차 유입: 넣는 시간(초)")
    parser.add_argument("--seed", type=int, default=324, help="순차 유입: 간격·사용자 고르기의 무작위 씨앗")
    parser.add_argument("--mix", choices=("default", "rule"), default="default", help="글 구성. rule은 모델 호출 없는 글만")
    parser.add_argument("--user-base", type=int, default=9101, help="테스트 사용자 번호 시작")
    parser.add_argument("--character", type=int, default=1)
    parser.add_argument("--real", action="store_true", help="실제 GMS를 부른다(유료). 없으면 가짜 GMS")
    parser.add_argument("--gate-delay", type=float, default=1.9, help="가짜 게이트 대기(초)")
    parser.add_argument("--extract-delay", type=float, default=4.4, help="가짜 추출 대기(초)")
    parser.add_argument("--embed-delay", type=float, default=0.5, help="가짜 임베딩 대기(초)")
    parser.add_argument("--scale", type=float, default=1.0, help="가짜 대기 시간에 곱하는 값. 0.1이면 도구 점검용, 0이면 대기 없음")
    parser.add_argument("--poll", type=float, default=None, help="상태 읽기 간격(초). 기본은 작업 500건 이하 0.25, 그 밖은 1")
    parser.add_argument("--timeout", type=float, default=1800.0, help="회차당 제한(초)")
    parser.add_argument("--tag", default="", help="결과 파일 이름에 붙일 꼬리표")
    parser.add_argument("--keep", action="store_true", help="끝난 뒤 테스트 행을 지우지 않는다")
    args = parser.parse_args()

    worker_counts = [int(part) for part in args.workers.split(",") if part.strip()]
    if not worker_counts or min(worker_counts) < 1 or args.users < 1 or args.messages < 1 or args.scale < 0:
        parser.error("워커 수·사용자 수·메시지 수는 1 이상, --scale은 0 이상이어야 한다.")
    if args.arrival is not None and (args.arrival <= 0 or args.duration <= 0):
        parser.error("--arrival과 --duration은 0보다 커야 한다.")

    get_settings.cache_clear()
    settings = get_settings()
    if not settings.database_url or not is_local_database(settings.database_url):
        print("로컬 DB가 아니어서 실행하지 않는다(테스트 행을 만들고 지운다).", file=sys.stderr)
        return 2

    mode = "real" if args.real else "fake"
    fake = None
    delays = None
    env = dict(os.environ)
    env["PYTHONUTF8"] = "1"
    env["MEMORY_TIMING_FILE"] = ""
    if args.real:
        per_round = args.users * args.messages if args.arrival is None else int(args.arrival * args.duration / 3600)
        total_jobs = per_round * len(worker_counts)
        print(f"실제 GMS를 부른다(유료). 작업 약 {total_jobs}건: 게이트 약 {total_jobs}회, 추출 약 {int(total_jobs * 0.32)}회 이상.", flush=True)
    else:
        delays = {"gate": args.gate_delay * args.scale, "extract": args.extract_delay * args.scale,
                  "embedding": args.embed_delay * args.scale}
        fake = FakeGms(delays["gate"], delays["extract"], delays["embedding"])
        env.update(fake.worker_env())
        print(f"가짜 GMS: {fake.base_url}", flush=True)

    user_ids = [args.user_base + i for i in range(args.users)]
    lo, hi = user_ids[0], user_ids[-1]
    burst_jobs = args.users * args.messages
    track_rows = args.arrival is None and burst_jobs <= TRACK_ROWS_LIMIT
    poll = args.poll if args.poll is not None else (0.25 if track_rows else 1.0)
    engine = create_engine(settings.database_url)
    RESULTS_DIR.mkdir(exist_ok=True)
    stamp = f"{date.today().isoformat()}-{mode}" + (f"-{args.tag}" if args.tag else "")
    rounds: list[dict] = []
    with Session(engine) as session:
        max_connections = session.scalar(text("SHOW max_connections"))
        session.rollback()
        try:
            for count in worker_counts:
                clean_test_rows(session, lo, hi)
                feeder = None
                if args.arrival is None:
                    seed_jobs(session, user_ids, args.character, args.messages, args.mix)
                else:
                    feeder = Feeder(session, user_ids, args.character, args.arrival, args.duration, args.seed, args.mix)
                if fake is not None:
                    fake.reset()
                procs, handles, paths = start_workers(count, env, stamp)
                try:
                    wait_workers_ready(procs, paths)
                    if feeder is None:
                        print(f"[워커 {count}개] 작업 {burst_jobs:,}건을 큐에 넣는다.", flush=True)
                        t0 = release_jobs(session, lo, hi)
                    else:
                        print(f"[워커 {count}개] 시간당 {args.arrival:,.0f}건 속도로 {args.duration:.0f}초 동안 넣는다"
                              f"(예정 {len(feeder.times):,}건).", flush=True)
                        t0 = datetime.now(timezone.utc)
                    watched = watch(session, lo, hi, procs, poll=poll, timeout=args.timeout, track_rows=track_rows, feeder=feeder)
                finally:
                    stop_workers(procs, handles)
                summary = summarize(session, lo, hi, t0, feeder.queued_at if feeder else {}, watched, count)
                if feeder is not None:
                    window_end = t0 + timedelta(seconds=args.duration)
                    done_in_window = session.scalar(
                        text(f"SELECT count(*) FROM ai.memory_jobs WHERE {SCOPE} AND status = 'done' AND updated_at <= :end"),
                        {"lo": lo, "hi": hi, "end": window_end},
                    )
                    session.rollback()
                    summary["arrival"] = arrival_stats(done_in_window or 0, watched, feeder, args.arrival)
                if fake is not None:
                    summary["fake"] = {**{k: fake.calls.get(k, 0) for k in ("gate", "extract", "embedding")},
                                       "peak_in_flight": fake.peak_in_flight}
                rounds.append(summary)
                print(f"[워커 {count}개] 완료 {summary['done']:,}/{summary['jobs']:,}, 반영까지 중앙값 {_num(summary['done_p50'], 1, 's')}, "
                      f"시간당 {_num(summary['per_hour'], 0, '건')}", flush=True)
        finally:
            if not args.keep:
                clean_test_rows(session, lo, hi)
            if fake is not None:
                fake.close()

    report = render(rounds, args, mode, delays, str(max_connections))
    out = RESULTS_DIR / f"worker-throughput-{stamp}.json"
    out.write_text(
        json.dumps({"mode": mode, "args": vars(args), "delays": delays, "max_connections": max_connections, "rounds": rounds},
                   ensure_ascii=False, indent=1, default=str),
        encoding="utf-8",
    )
    print()
    print(report)
    print(f"\n원본: {out}")
    problems = [r for r in rounds if r["out_of_order"] or r["peak_scope_running"] > 1 or r["done"] != r["jobs"]]
    return 1 if problems else 0


if __name__ == "__main__":
    raise SystemExit(main())
