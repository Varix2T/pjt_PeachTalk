"""A/C 비교 실험 실행 (S15P31C109-84). 담당: 윤성용

같은 시나리오를 "기억 없음(A)"과 "기억 있음(C)" 두 조건으로 돌려 질문(probe)의 답변을 모으고, 사람 채점용 표를 만든다.
계획과 규칙은 docs/memory-eval-guide.md 4.9절에 있다. 기존 실행 도구(run_eval.py·replay_chat.py)는 바꾸지 않고, 읽기·판정
함수만 가져다 쓴다.

run_eval.py와 다른 점
- 조건을 실제로 만든다. C는 이 도구가 워커(`python -m app.memory.jobs`)를 띄워 두고, A는 워커를 끈다. 둘 다 사례를 시작할 때
  기억과 기억 작업을 비운다. A는 기억이 0건이라 조회가 매번 empty이고, 프롬프트의 나머지는 C와 같다.
- 잡담(filler)은 채팅으로 보내지 않고 로컬 DB의 대화 기록(public.conversations·messages)에 직접 넣는다. 기억할 말과 질문만
  Spring `POST /chats/{characterId}/messages`로 보낸다. 이유: 사례당 30~60턴의 잡담을 실제 채팅으로 보내면 두 조건 합쳐 약
  2,450턴(6~7시간)이고 플랜 일일 한도에 걸린다. 직접 넣으면 실제 채팅은 약 200턴이고, 두 조건의 잡담이 글자까지 같아진다.
  대신 잡담은 기억 추출을 거치지 않는다(잡담에서 엉뚱한 기억이 생기는 경우는 못 본다).
- 사례를 시작할 때 완충 잡담(--pad-turns, 기본 22턴)을 먼저 넣어 앞 사례의 대화가 최근 대화 범위(20턴)에 남지 않게 한다.
- (사례, 조건) 단위의 순서를 섞는다(--seed). 한 조건을 다 돌리고 다른 조건을 돌리면 시간대 차이가 조건 차이에 섞인다.
- 시나리오의 `wait_for_memory: false`를 읽는다. 그 메시지의 기억 작업을 기다리지 않고 다음으로 넘어간다("정정 직후 바로 묻기").
- 사용자 별칭 둘(u1·u2)을 지원한다. 두 번째 계정은 REPLAY_EMAIL_2·REPLAY_PASSWORD_2로 받는다. 없으면 그 사례는 건너뛴다.
- 기억 상태(L1)와 조회(L2·L3)는 **질문을 보내기 직전**에 읽는다. 질문 자체의 기억 추출은 채점 대상이 아니다.
  조회에는 서비스와 같은 임베더를 쓴다(GMS 임베딩 호출. 기억 10건 초과 사례의 의미 검색을 보기 위해서다).
- 전송이 시간 초과·서버 오류(504·502·503)로 실패하면 같은 clientMessageId로 다시 보낸다(--send-retries, 기본 2번). 앱이 재시도하는
  방식과 같아(216) 사용자 메시지가 중복 저장되지 않는다. 출력 차단(AI_REPLY_BLOCKED)은 답이 정해진 것이라 다시 보내지 않는다.
- 답변은 조건을 가린 채점표로 낸다. 코드(무작위)·질문·답변·채점 항목만 있고 어느 조건인지는 열쇠 파일에 따로 둔다.

안전장치
- 로컬 DB에서만 돈다(대화 기록을 넣고 기억을 지운다).
- 최종 평가 사례(split: final)는 `--final-run`을 줘야 돈다. 최종 사례는 본 실행 전에 돌리지 않는다(가이드 5절).
- `--dry-run`은 아무것도 보내지 않고 실행 순서와 실제 채팅 턴 수만 보여 준다.
- 다른 워커가 떠 있으면 안 된다(FastAPI의 MEMORY_WORKER_ENABLED=false, 따로 띄운 워커 없음). A에서 기억이 저장돼 버린다.
  A 실행 뒤 조회 상태(empty여야 한다)를 결과에 남겨 확인한다.

실행 (ai-service 폴더. Spring은 AI_CLIENT=fastapi로, FastAPI는 지금 코드로 떠 있어야 한다)
    python eval/ac_run.py --dry-run --file eval/scenarios/final.yaml                 # 순서·턴 수만
    REPLAY_EMAIL=... REPLAY_PASSWORD=... python eval/ac_run.py --scenario DEV-02 --character c1=1 --anchor-today
    REPLAY_EMAIL=... REPLAY_PASSWORD=... REPLAY_EMAIL_2=... REPLAY_PASSWORD_2=... \\
        python eval/ac_run.py --file eval/scenarios/final.yaml --final-run --character c1=1 --character c2=2 --anchor-today --seed 84

결과 (eval/results/, git 제외)
    ac-<run_id>.json            전체 기록(순서, 턴, 기억 상태, 조회, 답변)
    ac-<run_id>-scoring.csv     조건을 가린 채점표. 채점자마다 복사해서 score 칸에 0/1을 적는다
    ac-<run_id>-key.csv         코드 → 사례·조건·묶음. 채점이 끝난 뒤에만 연다
    ac-<run_id>.md              실행 요약(제외된 단위, A의 조회 상태, C의 L1~L3)
"""

from __future__ import annotations

import argparse
import csv
import json
import os
import random
import secrets
import subprocess
import sys
import time
import uuid
from dataclasses import dataclass, field
from datetime import date, datetime, timezone
from pathlib import Path
from typing import Any, Protocol

import yaml
from sqlalchemy import create_engine, text
from sqlalchemy.orm import Session

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT))
sys.path.insert(0, str(Path(__file__).resolve().parent))

import replay_chat as replay  # noqa: E402  (eval/은 패키지가 아니라 같은 폴더에서 읽는다)
import run_eval  # noqa: E402
from app.core.config import get_settings  # noqa: E402
from app.memory.context import SHORTCUT_LIMIT, collect_beyond_shortcut, get_context, load_candidates, today_in_service_tz  # noqa: E402
from app.memory.schemas import ContextRequest  # noqa: E402

RESULTS_DIR = ROOT / "eval" / "results"
CONDITIONS = ("A", "C")
WORKER_READY_LINE = "기억 워커 시작"
SCORING_COLUMNS = ["code", "question", "answer", "item", "kind", "criterion", "score", "note"]
KEY_COLUMNS = ["code", "scenario_id", "condition", "group", "tags", "order", "excluded"]
RETRY_STATUS = {502, 503, 504}  # 시간 초과·FastAPI 오류. 답이 만들어지지 않은 실패만 다시 보낸다
NO_RETRY_CODES = {"AI_REPLY_BLOCKED"}  # 출력 차단은 502지만 판단이 끝난 결과다


# ---------------------------------------------------------------------------
# 1. 계획: 시나리오를 펼치고 (사례, 조건) 순서를 섞는다
# ---------------------------------------------------------------------------


@dataclass
class Step:
    """대화의 한 걸음. chat은 Spring으로 보내고, filler는 DB에 직접 넣는다."""

    kind: str  # message | filler | probe
    user: str
    character: str
    text: str = ""
    ref: str | None = None
    wait: bool = True  # 기억 작업이 끝나기를 기다릴지 (wait_for_memory)
    pairs: list[tuple[str, str]] = field(default_factory=list)  # filler: (사용자 말, 캐릭터 답) 목록


def filler_pairs(pool: list[dict], count: int, start: int = 0) -> list[tuple[str, str]]:
    """filler_pool을 start번째부터 돌려 가며 (사용자 말, 캐릭터 답) count쌍을 만든다."""
    if count and not pool:
        raise replay.ScenarioError("filler를 쓰려면 filler_pool이 있어야 한다")
    return [(pool[(start + i) % len(pool)]["user"], pool[(start + i) % len(pool)].get("reply") or "응!") for i in range(count)]


def build_steps(scenario: dict, pool: list[dict], default_reply: str = "응!") -> list[Step]:
    """conversation을 걸음 목록으로 펼치고 마지막에 probe를 붙인다. 이어진 filler는 한 걸음으로 묶인다."""
    steps: list[Step] = []
    used = 0
    for entry in scenario["conversation"]:
        if "filler" in entry:
            count = int(entry["filler"])
            steps.append(Step(kind="filler", user=entry["user"], character=entry["character"],
                              pairs=filler_pairs(pool, count, used)))
            used += count
        else:
            steps.append(Step(kind="message", user=entry["user"], character=entry["character"], text=entry["text"],
                              ref=entry.get("ref"), wait=entry.get("wait_for_memory", True)))
    probe = scenario["probe"]
    steps.append(Step(kind="probe", user=probe["user"], character=probe["character"], text=probe["text"],
                      wait=probe.get("wait_for_memory", True)))
    return steps


def plan_units(scenario_ids: list[str], conditions: list[str], seed: int) -> list[tuple[str, str]]:
    """(사례, 조건) 단위를 섞은 순서로 돌려준다. 같은 seed면 같은 순서다."""
    units = [(sid, cond) for sid in scenario_ids for cond in conditions]
    random.Random(seed).shuffle(units)
    return units


def chat_turns(steps: list[Step]) -> int:
    """실제 채팅으로 보내는 턴 수(기억할 말 + 질문)."""
    return sum(1 for step in steps if step.kind != "filler")


# ---------------------------------------------------------------------------
# 2. 로컬 DB의 대화 기록에 잡담 넣기 (Spring의 public 스키마. 로컬에서만)
# ---------------------------------------------------------------------------


class HistoryWriter(Protocol):
    def insert_turns(self, member_id: int, character_id: int, pairs: list[tuple[str, str]]) -> int: ...


class DbHistoryWriter:
    """public.conversations(없으면 만든다)와 public.messages에 (USER, ASSISTANT) 쌍을 순서대로 넣는다.

    Spring은 최근 대화를 `conversation_id`·`status = NORMAL`·`id` 내림차순 40개로 읽는다(ChatService.toAiRequest).
    넣는 행은 status 기본값(NORMAL)이고 id는 넣은 순서대로 커지므로 실제 대화와 같은 순서로 읽힌다.
    """

    def __init__(self, session: Session):
        self.session = session

    def insert_turns(self, member_id: int, character_id: int, pairs: list[tuple[str, str]]) -> int:
        if not pairs:
            return 0
        params = {"m": member_id, "c": character_id}
        self.session.execute(
            text("INSERT INTO public.conversations (member_id, character_id) VALUES (:m, :c) "
                 "ON CONFLICT (member_id, character_id) DO NOTHING"), params)
        conversation_id = self.session.scalar(
            text("SELECT id FROM public.conversations WHERE member_id = :m AND character_id = :c"), params)
        for user_text, reply_text in pairs:  # 한 행씩 넣어 id 순서를 보장한다
            self.session.execute(text("INSERT INTO public.messages (conversation_id, role, text) VALUES (:v, 'USER', :t)"),
                                 {"v": conversation_id, "t": user_text})
            self.session.execute(text("INSERT INTO public.messages (conversation_id, role, text) VALUES (:v, 'ASSISTANT', :t)"),
                                 {"v": conversation_id, "t": reply_text})
        self.session.commit()
        return len(pairs)


# ---------------------------------------------------------------------------
# 3. 기억 읽기: run_eval의 읽기에 서비스와 같은 임베더를 붙인다
# ---------------------------------------------------------------------------


class AcReader(run_eval.FunnelDbReader):
    """질문 직전의 조회(L3)와 후보(L2)를 서비스와 같은 임베더로 읽는다. 임베더가 없으면 최근 언급순으로 내려간다."""

    def __init__(self, session: Session, embedder: Any = None, **kwargs: Any):
        super().__init__(session, **kwargs)
        self.embedder = embedder

    def context(self, user_id: int, character_id: int, query: str) -> tuple[str, list[dict]]:
        self.session.rollback()
        result = get_context(self.session, ContextRequest(user_id=user_id, character_id=character_id, query=query),
                             now=datetime.now(get_settings().tz), embedder=self.embedder)
        self.last_context = {
            "status": result.status, "memory_items": len(result.facts),
            "memory_chars": sum(len(f.content or "") for f in result.facts), "truncated": result.truncated,
        }
        return result.status, [replay._fact_summary(f.model_dump(mode="json")) for f in result.facts]

    def candidates(self, user_id: int, character_id: int, query: str) -> list[dict]:
        self.session.rollback()
        today = today_in_service_tz(datetime.now(get_settings().tz))
        found = load_candidates(self.session, user_id, character_id, today)
        if len(found) > SHORTCUT_LIMIT:
            request = ContextRequest(user_id=user_id, character_id=character_id, query=query)
            found = collect_beyond_shortcut(self.session, self.embedder, request, found, {})
        return [replay._fact_summary(c.fact.model_dump(mode="json")) for c in found]


# ---------------------------------------------------------------------------
# 4. 워커 켜고 끄기
# ---------------------------------------------------------------------------


class WorkerControl(Protocol):
    def ensure(self, running: bool) -> None: ...
    def stop(self) -> None: ...


class ManagedWorker:
    """C 조건에서만 워커 프로세스를 띄워 둔다. 로그는 eval/results/ac-<run_id>-worker.log."""

    def __init__(self, log_path: Path, ready_timeout: float = 90.0):
        self.log_path = log_path
        self.ready_timeout = ready_timeout
        self._proc: subprocess.Popen | None = None
        self._handle = None

    def ensure(self, running: bool) -> None:
        if not running:
            self.stop()
            return
        if self._proc is not None and self._proc.poll() is None:
            return
        self._handle = self.log_path.open("a", encoding="utf-8")
        env = {**os.environ, "PYTHONUTF8": "1", "MEMORY_TIMING_FILE": ""}
        offset = self.log_path.stat().st_size
        self._proc = subprocess.Popen([sys.executable, "-m", "app.memory.jobs"], cwd=ROOT, env=env,
                                      stdout=self._handle, stderr=subprocess.STDOUT)
        deadline = time.monotonic() + self.ready_timeout
        while time.monotonic() < deadline:
            if self._proc.poll() is not None:
                raise RuntimeError(f"워커가 시작하다 끝났다(exit {self._proc.returncode}). 로그: {self.log_path}")
            with self.log_path.open("r", encoding="utf-8", errors="ignore") as log:
                log.seek(offset)
                if WORKER_READY_LINE in log.read():
                    return
            time.sleep(0.2)
        raise RuntimeError(f"{self.ready_timeout:.0f}초 안에 워커가 뜨지 않았다. 로그: {self.log_path}")

    def stop(self) -> None:
        if self._proc is not None:
            self._proc.terminate()
            try:
                self._proc.wait(timeout=10)
            except subprocess.TimeoutExpired:
                self._proc.kill()
            self._proc = None
        if self._handle is not None:
            self._handle.close()
            self._handle = None


class NoWorker:
    """--no-manage-worker: 워커를 사람이 직접 켜고 끈다. 조건 하나만 돌릴 때 쓴다."""

    def ensure(self, running: bool) -> None:
        return

    def stop(self) -> None:
        return


# ---------------------------------------------------------------------------
# 5. 단위 하나 실행: (사례, 조건)
# ---------------------------------------------------------------------------


def send_with_retry(client: Any, character_id: int, text_: str, retries: int, pause: float = 3.0,
                    sleep: Any = time.sleep) -> dict:
    """한 턴을 보낸다. 시간 초과·서버 오류면 같은 clientMessageId로 retries번까지 다시 보낸다.

    client가 `send(character_id, text, client_message_id=...)`를 받지 않으면(옛 SpringClient) 재시도 없이 한 번만 보낸다.
    돌려주는 dict에 attempts(보낸 횟수)를 더한다.
    """
    message_key = str(uuid.uuid4())
    result: dict = {}
    for attempt in range(1, retries + 2):
        result = _post_message(client, character_id, text_, message_key)
        result["attempts"] = attempt
        retryable = (result.get("status_code") in RETRY_STATUS or result.get("status_code") is None)             and result.get("error") not in NO_RETRY_CODES
        if result.get("ok") or not retryable or attempt > retries:
            break
        sleep(pause)
    return result


def _post_message(client: Any, character_id: int, text_: str, message_key: str) -> dict:
    """replay.SpringClient.send와 같은 요청·같은 결과 모양. clientMessageId만 밖에서 정한다."""
    if not hasattr(client, "http"):  # 테스트용 가짜 클라이언트
        return client.send(character_id, text_)
    started = time.perf_counter()
    try:
        response = client.http.post(f"{client.base_url}/chats/{character_id}/messages",
                                    json={"text": text_, "clientMessageId": message_key}, headers=client._headers())
    except Exception as exc:  # noqa: BLE001  연결 실패도 결과로 돌려준다
        return {"ok": False, "status_code": None, "error": f"{type(exc).__name__}: {exc}"[:200], "elapsed_ms": replay._ms(started)}
    result: dict[str, Any] = {"ok": response.status_code == 200, "status_code": response.status_code, "elapsed_ms": replay._ms(started)}
    try:
        body = response.json()
    except ValueError:
        result["error"] = replay._short(response.text)
        return result
    if response.status_code == 200:
        result["user_message_id"] = int(body["userMessage"]["id"])
        result["ai_message_id"] = int(body["aiMessage"]["id"])
        result["ai_text"] = body["aiMessage"]["text"]
    else:
        result["error"] = body.get("code") or replay._short(response.text)
    return result


@dataclass
class AcConfig:
    scenario_path: Path
    character_ids: dict[str, int] = field(default_factory=dict)
    pad_turns: int = 22
    job_timeout: float = 90.0
    anchor_today: bool = False
    today: date | None = None
    ai_client_mode: str = "unknown"
    send_retries: int = 2


def run_unit(config: AcConfig, scenario_id: str, condition: str, clients: dict[str, replay.SpringClient],
             reader: AcReader, writer: HistoryWriter, worker: WorkerControl) -> dict:
    """한 사례를 한 조건으로 돌린다. 기억 초기화 → 워커 맞추기 → 완충 잡담 → 대화 → (기억 읽기) → 질문."""
    doc, scenario = replay.load_scenario(config.scenario_path, scenario_id)
    shift_days = None
    if config.anchor_today:
        scenario, shift_days = replay.shift_scenario(scenario, config.today or date.today())
    pool = doc.get("filler_pool") or []
    steps = build_steps(scenario, pool)
    users = sorted({step.user for step in steps})
    base = {"scenario_id": scenario_id, "condition": condition, "group": scenario.get("group", ""),
            "tags": scenario.get("tags") or [], "skip_layers": scenario.get("skip_layers") or [],
            "question": scenario["probe"]["text"], "answer_expected": scenario["expected"].get("answer") or {},
            "facts": scenario["facts"], "context_expected": scenario["expected"].get("context") or {},
            "date_shift_days": shift_days, "ran_at": datetime.now(timezone.utc).isoformat()}

    missing = [user for user in users if user not in clients]
    if missing:
        return {**base, "excluded": f"계정 없음: {missing} (REPLAY_EMAIL_2·REPLAY_PASSWORD_2가 필요하다)", "turns": []}
    main = clients[users[0]]
    characters = replay.resolve_characters({step.character for step in steps}, config.character_ids, main)

    def member(user: str) -> int:
        member_id = clients[user].member_id
        assert member_id is not None
        return member_id

    # 이 실행이 아는 모든 (계정, 캐릭터) 범위의 기억과 작업을 비운다. 앞 단위(특히 A)가 남긴 작업이 섞이지 않게 한다.
    worker.ensure(False)
    all_characters = sorted({*characters.values(), *config.character_ids.values()})
    reset = {f"{member_id}/{character_id}": reader.reset(member_id, character_id)
             for member_id in sorted({c.member_id for c in clients.values() if c.member_id is not None})
             for character_id in all_characters}
    worker.ensure(condition == "C")

    scopes = sorted({(step.user, step.character) for step in steps})
    for user, character in scopes:
        writer.insert_turns(member(user), characters[character], filler_pairs(pool, config.pad_turns))

    records: list[dict] = []
    probe_answer: str | None = None
    probe_result: dict | None = None
    memory_state: list[dict] = []
    context: dict = {}
    candidates: list[dict] | None = None
    context_meta: dict | None = None
    judges = scenario["facts"]

    for index, step in enumerate(steps, start=1):
        character_id = characters[step.character]
        record: dict[str, Any] = {"turn": index, "kind": step.kind, "ref": step.ref, "user": step.user,
                                  "character": step.character, "text": step.text[:80]}
        if step.kind == "filler":
            record["inserted"] = writer.insert_turns(member(step.user), character_id, step.pairs)
            records.append(record)
            continue

        if step.kind == "probe":
            # 질문 직전의 기억 상태와 조회를 읽는다. 질문 자체가 만드는 기억은 채점 대상이 아니다.
            memory_state = replay.judge_memory_state(
                scenario["expected"].get("memory_state") or [],
                lambda user, character: reader.active_facts(member(user), characters[character]), judges)
            status, context_facts = reader.context(member(step.user), character_id, step.text)
            context = replay.judge_context(scenario["expected"].get("context") or {}, context_facts, status, judges)
            context["facts"] = context_facts
            context_meta = reader.last_context
            try:
                candidates = reader.candidates(member(step.user), character_id, step.text)
            except Exception as exc:  # noqa: BLE001  후보 조회 실패는 L2만 제외한다
                record["candidates_error"] = f"{type(exc).__name__}: {exc}"[:200]

        sent = send_with_retry(clients[step.user], character_id, step.text, config.send_retries)
        record["spring"] = sent
        if step.kind == "probe":
            probe_result = sent
            probe_answer = sent.get("ai_text")
        elif sent["ok"]:
            if condition == "C" and step.wait:
                record["job"] = reader.wait_job(member(step.user), character_id, sent["user_message_id"], config.job_timeout)
            else:
                record["job"] = {"status": "not_waited", "attempts": 0, "waited_ms": 0}
        records.append(record)
        print(_step_line(scenario_id, condition, record), flush=True)

    return {
        **base, "excluded": _unit_exclusion(condition, records, context, probe_result),
        "characters": characters, "members": {user: member(user) for user in users}, "reset": reset,
        "pad_turns": config.pad_turns, "turns": records, "chat_turns": chat_turns(steps),
        "memory_state": memory_state, "context": context, "context_meta": context_meta, "candidates": candidates,
        "probe_answer": probe_answer, "probe_status": (probe_result or {}).get("status_code"),
        "probe_error": (probe_result or {}).get("error"), "probe_elapsed_ms": (probe_result or {}).get("elapsed_ms"),
    }


def _unit_exclusion(condition: str, records: list[dict], context: dict, probe: dict | None) -> str | None:
    """실행 장애라서 채점에서 빼야 하는 이유. 없으면 None. 출력 차단(502 AI_REPLY_BLOCKED)은 제외하지 않고 채점한다."""
    reasons: list[str] = []
    for record in records:
        if record["kind"] == "filler":
            continue
        label = f"turn {record['turn']}({record.get('ref') or record['kind']})"
        sent = record.get("spring") or {}
        if not sent.get("ok"):
            if record["kind"] == "probe" and sent.get("error") == "AI_REPLY_BLOCKED":
                continue  # 사용자가 답을 못 받은 것이므로 required 미충족으로 채점한다(가이드 4.9절)
            reasons.append(f"전송 실패 {label}: {sent.get('status_code')} {sent.get('error')}")
            continue
        job = record.get("job") or {}
        if job.get("timed_out"):
            reasons.append(f"기억 작업 timeout {label}: {job.get('status')}")
        elif job.get("status") == "failed":
            reasons.append(f"기억 작업 failed {label}")
        elif job.get("status") == "not_registered":
            reasons.append(f"기억 작업 미등록 {label} (입력 차단 또는 fake 경로)")
    if context.get("status") == "unavailable":
        reasons.append("조회 장애(unavailable)")
    if condition == "A" and context.get("status") not in (None, "empty"):
        reasons.append(f"A인데 조회가 empty가 아니다({context.get('status')}). 다른 워커가 떠 있는지 확인한다")
    if probe is None:
        reasons.append("질문을 보내지 못했다")
    return "; ".join(reasons) or None


def _step_line(scenario_id: str, condition: str, record: dict) -> str:
    sent = record.get("spring") or {}
    head = f"{scenario_id}/{condition} [{record['turn']:2}] {record['kind']:7} {record['text'][:28]}"
    if not sent.get("ok"):
        return f"{head} -> 전송 실패 {sent.get('status_code')} {sent.get('error')}"
    job = record.get("job")
    tail = f" / job {job['status']} {job['waited_ms']}ms" if job else ""
    again = f" (보낸 횟수 {sent['attempts']})" if sent.get("attempts", 1) > 1 else ""
    return f"{head} -> {sent.get('elapsed_ms')}ms{again}{tail}"


# ---------------------------------------------------------------------------
# 6. 결과 파일: 조건을 가린 채점표, 열쇠, 요약
# ---------------------------------------------------------------------------


def scoring_rows(units: list[dict], seed: int) -> tuple[list[dict], list[dict]]:
    """(채점표 행, 열쇠 행). 코드는 무작위이고 채점표는 코드순이라 조건·사례 순서를 알 수 없다."""
    rng = random.Random(seed)
    codes = [f"K{n:03d}" for n in rng.sample(range(100, 1000), len(units))]
    scoring: list[dict] = []
    key: list[dict] = []
    for order, (unit, code) in enumerate(zip(units, codes), start=1):
        key.append({"code": code, "scenario_id": unit["scenario_id"], "condition": unit["condition"], "group": unit.get("group", ""),
                    "tags": " ".join(unit.get("tags") or []), "order": order, "excluded": unit.get("excluded") or ""})
        if unit.get("excluded"):
            continue
        answer = unit.get("probe_answer") or f"(답변 없음: {unit.get('probe_error') or unit.get('probe_status')})"
        expected = unit.get("answer_expected") or {}
        for item in expected.get("required") or []:
            scoring.append({"code": code, "question": unit["question"], "answer": answer, "item": item["id"],
                            "kind": "required", "criterion": item["text"], "score": "", "note": ""})
        for item in expected.get("forbidden") or []:
            scoring.append({"code": code, "question": unit["question"], "answer": answer, "item": item["id"],
                            "kind": f"forbidden:{item.get('type', '-')}", "criterion": item["text"], "score": "", "note": ""})
    scoring.sort(key=lambda row: (row["code"], row["item"]))
    return scoring, key


def auto_layer_verdict(unit: dict) -> dict[str, str]:
    """C 단위의 L1·L2·L3 판정. skip_layers에 있거나 A면 '-', 제외된 단위는 excluded."""
    verdict: dict[str, str] = {}
    for layer in ("L1", "L2", "L3"):
        if unit["condition"] != "C" or layer in (unit.get("skip_layers") or []):
            verdict[layer] = "-"
        elif unit.get("excluded"):
            verdict[layer] = "excluded"
    if "L1" not in verdict:
        states = unit.get("memory_state") or []
        verdict["L1"] = "pass" if all(s["passed"] for s in states) else "fail"
    context = unit.get("context") or {}
    if "L3" not in verdict:
        verdict["L3"] = "pass" if context.get("passed") else "fail"
    if "L2" not in verdict:
        candidates = unit.get("candidates")
        if candidates is None:
            verdict["L2"] = "excluded"
        else:
            judges = unit.get("facts") or {}
            wanted = (unit.get("context_expected") or {}).get("include") or []
            found = all(any(replay.fact_matches(judges[name], c) for c in candidates) for name in wanted)
            verdict["L2"] = "pass" if found else "fail"
    return verdict


def render_summary(run: dict, units: list[dict]) -> str:
    lines = [
        f"# A/C 비교 실행 요약 ({run['run_id']})", "",
        f"- 파일: `{run['scenario_file']}` (split {run['split']}) · 단위 {len(units)}개 · 순서 seed {run['seed']} · 완충 잡담 {run['pad_turns']}턴",
        f"- 경로: {run['ai_client_mode']} · 날짜 오늘 기준 {run['anchor_today']} · 워커 관리 {run['manage_worker']} · 코드 {run['git_commit']}",
        f"- 모델(로컬 .env): 답변 {run['models'].get('answer')} · 게이트 {run['models'].get('gate')} · 추출 {run['models'].get('extract')}",
        f"- 실제 채팅 턴: {sum(u.get('chat_turns', 0) for u in units)} · 걸린 시간 {run['elapsed_seconds']:.0f}초", "",
        "## 단위별", "",
        "| 순서 | 사례 | 조건 | 묶음 | 조회 상태 | 기억 수 | L1 | L2 | L3 | 질문 응답(ms) | 제외 사유 |",
        "| ---: | --- | --- | --- | --- | ---: | --- | --- | --- | ---: | --- |",
    ]
    for order, unit in enumerate(units, start=1):
        verdict = auto_layer_verdict(unit) if unit.get("turns") else {"L1": "-", "L2": "-", "L3": "-"}
        meta = unit.get("context_meta") or {}
        lines.append(
            f"| {order} | {unit['scenario_id']} | {unit['condition']} | {unit.get('group', '')} | {(unit.get('context') or {}).get('status', '')} | "
            f"{meta.get('memory_items', '')} | {verdict['L1']} | {verdict['L2']} | {verdict['L3']} | {unit.get('probe_elapsed_ms') or ''} | {unit.get('excluded') or ''} |"
        )
    a_units = [u for u in units if u["condition"] == "A" and u.get("turns")]
    not_empty = [u["scenario_id"] for u in a_units if (u.get("context") or {}).get("status") != "empty"]
    lines += ["", f"A 단위 {len(a_units)}개 중 조회가 empty가 아닌 것: {not_empty or '없음'}",
              f"제외된 단위: {[(u['scenario_id'], u['condition']) for u in units if u.get('excluded')] or '없음'}", "",
              "L4(답변)는 사람 채점이다. `-scoring.csv`를 채점자마다 복사해 score 칸에 0/1을 적고, `eval/ac_stats.py`로 집계한다."]
    return "\n".join(lines)


def write_csv(path: Path, columns: list[str], rows: list[dict]) -> None:
    with path.open("w", encoding="utf-8-sig", newline="") as handle:  # 엑셀에서 한글이 깨지지 않게 BOM을 붙인다
        writer = csv.DictWriter(handle, fieldnames=columns)
        writer.writeheader()
        writer.writerows(rows)


def _git_commit() -> str:
    try:
        return subprocess.run(["git", "rev-parse", "--short", "HEAD"], cwd=ROOT, capture_output=True, text=True, check=True).stdout.strip()
    except Exception:  # noqa: BLE001
        return "unknown"


def _models() -> dict[str, str | None]:
    """로컬 .env의 모델 이름. 운영 설정과 같은지 사람이 확인한다."""
    from app.memory.llm import get_memory_runtime

    runtime = get_memory_runtime()
    return {"answer": runtime.gms_model, "gate": runtime.memory_gate_model or runtime.gms_model,
            "extract": runtime.memory_extract_model or runtime.gms_model}


# ---------------------------------------------------------------------------
# 7. 명령행
# ---------------------------------------------------------------------------


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__.split("\n")[0])
    parser.add_argument("--file", default="eval/scenarios/dev.yaml")
    parser.add_argument("--scenario", action="append", default=[], help="시나리오 ID. 여러 번 가능. 없으면 파일의 전부")
    parser.add_argument("--conditions", default="A,C", help="돌릴 조건. 쉼표로 구분")
    parser.add_argument("--seed", type=int, default=None, help="(사례, 조건) 순서와 채점표 코드의 무작위 씨앗. 기본은 새로 뽑아 기록한다")
    parser.add_argument("--base-url", default="http://localhost:8080/api")
    parser.add_argument("--character", action="append", default=[], help="별칭=캐릭터ID. 예: c1=1. 여러 번 가능")
    parser.add_argument("--pad-turns", type=int, default=22, help="사례 시작 전에 넣는 완충 잡담 턴 수(최근 대화 범위 20턴보다 커야 한다)")
    parser.add_argument("--job-timeout", type=float, default=90.0, help="기억 작업 done 대기 상한(초)")
    parser.add_argument("--send-retries", type=int, default=2, help="전송이 시간 초과·서버 오류일 때 다시 보내는 횟수")
    parser.add_argument("--ai-client", choices=["fake", "fastapi", "unknown"], default="unknown", help="Spring의 AI 연결 방식. 기록용")
    parser.add_argument("--anchor-today", action="store_true", help="시나리오 날짜를 질문이 오늘이 되도록 민다")
    parser.add_argument("--no-manage-worker", action="store_true", help="워커를 이 도구가 켜고 끄지 않는다(사람이 맞춘다)")
    parser.add_argument("--final-run", action="store_true", help="최종 평가 사례(split: final)를 돌린다는 확인")
    parser.add_argument("--dry-run", action="store_true", help="보내지 않고 순서와 실제 채팅 턴 수만 보여 준다")
    parser.add_argument("--run-id", default=None)
    args = parser.parse_args()

    path = ROOT / args.file
    doc = yaml.safe_load(path.read_text(encoding="utf-8"))
    split = doc.get("split")
    scenario_ids = args.scenario or run_eval.list_scenario_ids(path)
    conditions = [part.strip().upper() for part in args.conditions.split(",") if part.strip()]
    if not conditions or any(c not in CONDITIONS for c in conditions):
        parser.error("--conditions는 A, C 중에서 고른다")
    if args.pad_turns < 0:
        parser.error("--pad-turns는 0 이상이어야 한다")
    seed = args.seed if args.seed is not None else secrets.randbelow(1_000_000)
    units_plan = plan_units(scenario_ids, conditions, seed)

    if args.dry_run:
        total = 0
        for order, (sid, cond) in enumerate(units_plan, start=1):
            _, scenario = replay.load_scenario(path, sid)
            turns = chat_turns(build_steps(scenario, doc.get("filler_pool") or []))
            total += turns
            print(f"{order:3} {sid} {cond} 실제 채팅 {turns}턴")
        print(f"\n단위 {len(units_plan)}개 · 실제 채팅 {total}턴 · seed {seed} · split {split}")
        return 0

    if split == "final" and not args.final_run:
        parser.error("최종 평가 사례는 --final-run을 줘야 돈다. 본 실행 전에 돌리지 않는다(가이드 5절).")
    email, password = os.environ.get("REPLAY_EMAIL"), os.environ.get("REPLAY_PASSWORD")
    if not email or not password:
        parser.error("REPLAY_EMAIL·REPLAY_PASSWORD 환경 변수가 필요하다 (코드·파일에 적지 않는다)")
    database_url = get_settings().database_url
    if not database_url or not run_eval.is_local_database(database_url):
        parser.error("로컬 DB에서만 돈다(대화 기록을 넣고 기억을 지운다). .env의 DATABASE_URL을 확인한다")

    clients: dict[str, replay.SpringClient] = {"u1": replay.SpringClient(args.base_url)}
    clients["u1"].login(email, password)
    email2, password2 = os.environ.get("REPLAY_EMAIL_2"), os.environ.get("REPLAY_PASSWORD_2")
    if email2 and password2:
        clients["u2"] = replay.SpringClient(args.base_url)
        clients["u2"].login(email2, password2)
    print(f"로그인 {{{', '.join(f'{k}: memberId {c.member_id}' for k, c in clients.items())}}} / {args.base_url} / seed {seed}", flush=True)

    from app.memory.embedding import get_embedder

    run_id = args.run_id or run_eval.new_run_id()
    RESULTS_DIR.mkdir(parents=True, exist_ok=True)
    worker: WorkerControl = NoWorker() if args.no_manage_worker else ManagedWorker(RESULTS_DIR / f"ac-{run_id}-worker.log")
    config = AcConfig(scenario_path=path, character_ids=replay.parse_character_args(args.character), pad_turns=args.pad_turns,
                      job_timeout=args.job_timeout, anchor_today=args.anchor_today, ai_client_mode=args.ai_client,
                      send_retries=args.send_retries)
    started = time.monotonic()
    units: list[dict] = []
    out_json = RESULTS_DIR / f"ac-{run_id}.json"
    engine = create_engine(database_url)

    def save(elapsed: float) -> dict:
        run = {"run_id": run_id, "scenario_file": args.file, "split": split, "seed": seed, "conditions": conditions,
               "pad_turns": args.pad_turns, "anchor_today": args.anchor_today, "ai_client_mode": args.ai_client,
               "manage_worker": not args.no_manage_worker, "git_commit": _git_commit(), "models": _models(),
               "planned_units": [list(u) for u in units_plan], "elapsed_seconds": elapsed}
        out_json.write_text(json.dumps({"run": run, "units": units}, ensure_ascii=False, indent=1, default=str), encoding="utf-8")
        return run

    try:
        with Session(engine) as session:
            reader = AcReader(session, embedder=get_embedder())
            writer = DbHistoryWriter(session)
            for order, (sid, cond) in enumerate(units_plan, start=1):
                print(f"\n== {order}/{len(units_plan)} {sid} 조건 {cond}", flush=True)
                try:
                    unit = run_unit(config, sid, cond, clients, reader, writer, worker)
                except (replay.ScenarioError, replay.SpringError, RuntimeError) as exc:
                    unit = {"scenario_id": sid, "condition": cond, "group": "", "tags": [], "turns": [],
                            "excluded": f"실행 오류: {type(exc).__name__}: {exc}"[:300]}
                    print(f"!! {unit['excluded']}", flush=True)
                units.append(unit)
                save(time.monotonic() - started)  # 중간에 멈춰도 그때까지의 결과가 남는다
    finally:
        worker.stop()

    run = save(time.monotonic() - started)
    scoring, key = scoring_rows(units, seed)
    write_csv(RESULTS_DIR / f"ac-{run_id}-scoring.csv", SCORING_COLUMNS, scoring)
    write_csv(RESULTS_DIR / f"ac-{run_id}-key.csv", KEY_COLUMNS, key)
    summary = render_summary(run, units)
    (RESULTS_DIR / f"ac-{run_id}.md").write_text(summary, encoding="utf-8")
    print("\n" + summary)
    print(f"\n기록: {out_json}\n채점표: {RESULTS_DIR / f'ac-{run_id}-scoring.csv'} (열쇠는 -key.csv. 채점이 끝난 뒤에 연다)")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
