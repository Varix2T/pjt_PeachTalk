"""같은 프로세스 워커가 추출 중일 때 FastAPI 응답이 얼마나 늦어지는지 측정 (S15P31C109-236).

워커(`MEMORY_WORKER_ENABLED=true`)는 FastAPI와 같은 이벤트 루프에서 돈다. 게이트·추출 LLM 호출은 비동기라
루프를 막지 않지만, 임베딩 호출(`httpx.Client`)과 DB 접근은 동기라 그 순간 루프가 멈춘다. 멈춘 시간이
채팅 응답에 얼마나 얹히는지를 두 가지로 잰다.

1. **탐침(probe)**: `GET /health`(DB·LLM 없음)를 50ms 간격으로 계속 부른다. 루프가 막히면 이 응답이 늦어진다.
   워커가 쉴 때(idle)와 추출할 때(extract)의 지연 분포를 비교한다. 루프가 막힌 시간을 직접 재는 지표다.
2. **채팅 B**: 추출이 도는 동안 다른 캐릭터로 실제 `/chat`(Spring 경유)을 보내 왕복을 잰다. 쉴 때 보낸 B와 비교한다.
   답변 모델 시간(5~7초)이 섞여 있어 잡음이 크다. 참고용.

실행 (ai-service 폴더. Spring `AI_CLIENT=fastapi`, FastAPI 워커 켬, DB·Redis. 로그인 정보는 .env의 REPLAY_*):

    python eval/worker_overlap_check.py --rounds 3 --memory-character 2 --chat-character 1

- 기억을 남길 메시지 A는 `--memory-character`(기억이 비어 있는 캐릭터)로 보낸다. 라운드마다 기억 2건쯤 생겨 임베딩이 2번 돈다.
- 채팅 B는 `--chat-character`로 보낸다. 잡담이라 기억이 남지 않는다(게이트만 돈다).
- 결과: 표준 출력(markdown 표)과 `eval/results/worker-overlap-<날짜>.json`(git 제외).
- GMS 호출: 기준 B 3회 × 3 + 라운드마다 A 3 + B 3 + 게이트·추출·임베딩 약 4 ≈ 40회(3라운드).
"""
from __future__ import annotations

import argparse
import json
import statistics
import sys
import threading
import time
from datetime import date
from pathlib import Path

import httpx
from sqlalchemy import create_engine, text
from sqlalchemy.orm import Session

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))

from app.core.config import get_settings  # noqa: E402
from eval.replay_chat import SpringClient  # noqa: E402
from eval.retry_check import _login_info  # noqa: E402

RESULTS_DIR = Path(__file__).resolve().parent / "results"

# 라운드마다 기억이 2건쯤 남는 메시지. 일정 1개 + 취향·사실 1개
MEMORY_TEXTS = [
    "다음 주 토요일 오후 3시에 대학 친구 결혼식에 가. 그리고 나 고양이 키우는데 이름은 모모야.",
    "12월 1일부터 3일까지 제주도 여행 가기로 했어. 비행기는 아침 9시야. 나 비행기 타면 꼭 창가 앉아.",
    "이번 주 금요일 저녁 7시에 치과 예약 있어. 그리고 나 커피 못 마셔서 카페 가면 늘 캐모마일 시켜.",
]
# 기억이 남지 않는 잡담
CHAT_TEXTS = ["오늘 날씨 어때?", "요즘 무슨 노래 들어?", "저녁 뭐 먹을까?", "주말에 뭐 해?", "ㅋㅋ 그렇구나", "심심해"]


# ---------------------------------------------------------------------------
# 1. 탐침: 50ms마다 /health. 단계(phase) 라벨을 밖에서 바꾼다
# ---------------------------------------------------------------------------


class Probe:
    def __init__(self, url: str, interval: float):
        self.url, self.interval = url, interval
        self.phase = "idle"
        self.samples: list[dict] = []  # {t, phase, ms, ok}
        self._stop = threading.Event()
        self._thread = threading.Thread(target=self._run, daemon=True)
        self._http = httpx.Client(timeout=30.0)

    def start(self) -> None:
        self._thread.start()

    def stop(self) -> None:
        self._stop.set()
        self._thread.join()

    def _run(self) -> None:
        while not self._stop.is_set():
            phase = self.phase  # 요청을 보낸 시점의 단계. 막힌 동안 단계가 바뀌어도 막힘은 보낸 단계 것이다
            started = time.perf_counter()
            ok = True
            try:
                self._http.get(self.url)
            except httpx.HTTPError:
                ok = False
            ms = (time.perf_counter() - started) * 1000
            self.samples.append({"t": time.time(), "phase": phase, "ms": round(ms, 1), "ok": ok})
            time.sleep(max(0.0, self.interval - ms / 1000))


# ---------------------------------------------------------------------------
# 2. 집계. 순수 함수라 단위 테스트 대상
# ---------------------------------------------------------------------------


def summarize(samples: list[dict], stall_ms: float = 100.0) -> dict:
    """지연 분포와 '막힘'(stall_ms 초과) 횟수·합계. 빈 입력이면 n=0."""
    values = sorted(s["ms"] for s in samples if s.get("ok", True))
    if not values:
        return {"n": 0}
    idx = lambda q: values[min(len(values) - 1, int(round(q * (len(values) - 1))))]  # noqa: E731
    stalls = [v for v in values if v > stall_ms]
    return {
        "n": len(values), "p50": statistics.median(values), "p95": idx(0.95), "max": values[-1],
        "stalls": len(stalls), "stall_total_ms": round(sum(v - stall_ms for v in stalls), 1),
        "failed": sum(1 for s in samples if not s.get("ok", True)),
    }


def phase_stats(samples: list[dict], stall_ms: float = 100.0) -> dict[str, dict]:
    phases = sorted({s["phase"] for s in samples})
    return {p: summarize([s for s in samples if s["phase"] == p], stall_ms) for p in phases}


def worst(samples: list[dict], top: int = 5) -> list[dict]:
    return sorted(samples, key=lambda s: -s["ms"])[:top]


# ---------------------------------------------------------------------------
# 3. 실행
# ---------------------------------------------------------------------------


def job_status(session: Session, user_id: int, character_id: int, message_id: int) -> str | None:
    session.rollback()
    return session.execute(text(
        "select status from ai.memory_jobs where user_id=:u and character_id=:c and source_message_id=:m"
    ), {"u": user_id, "c": character_id, "m": message_id}).scalar()


def unfinished(session: Session) -> int:
    session.rollback()
    return int(session.execute(text(
        "select count(*) from ai.memory_jobs where status not in ('done','failed')")).scalar_one())


def wait_until(predicate, timeout: float, poll: float = 0.3) -> bool:
    started = time.perf_counter()
    while time.perf_counter() - started < timeout:
        if predicate():
            return True
        time.sleep(poll)
    return False


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--rounds", type=int, default=3)
    parser.add_argument("--memory-character", type=int, required=True, help="기억을 남길 캐릭터 ID (기억이 비어 있어야 함)")
    parser.add_argument("--chat-character", type=int, required=True, help="채팅 B를 보낼 캐릭터 ID")
    parser.add_argument("--base-url", default="http://localhost:8080/api")
    parser.add_argument("--fastapi-url", default="http://127.0.0.1:8000")
    parser.add_argument("--probe-interval", type=float, default=0.05)
    parser.add_argument("--idle-seconds", type=float, default=15.0)
    parser.add_argument("--baseline-chats", type=int, default=3)
    parser.add_argument("--stall-ms", type=float, default=100.0)
    parser.add_argument("--job-timeout", type=float, default=120.0)
    args = parser.parse_args(argv)
    if args.rounds > len(MEMORY_TEXTS):
        parser.error(f"--rounds는 {len(MEMORY_TEXTS)} 이하")

    client = SpringClient(args.base_url, timeout=60.0)
    client.login(*_login_info())
    engine = create_engine(get_settings().database_url)
    probe = Probe(f"{args.fastapi_url}/health", args.probe_interval)
    result: dict = {"rounds": [], "baseline_chats": [], "at": time.strftime("%Y-%m-%dT%H:%M:%S%z"),
                    "member_id": client.member_id, "stall_ms": args.stall_ms}

    with Session(engine) as session:
        if unfinished(session):
            print("미완료 기억 작업이 있어 기준 측정을 시작할 수 없다. 워커가 비울 때까지 기다린다.")
            wait_until(lambda: unfinished(session) == 0, args.job_timeout)

        probe.start()
        # 기준 1: 워커가 쉴 때 탐침만
        probe.phase = "idle"
        print(f"[idle] 탐침 {args.idle_seconds:.0f}초")
        time.sleep(args.idle_seconds)

        # 기준 2: 워커가 쉴 때 채팅 B
        for i in range(args.baseline_chats):
            probe.phase = "chat_B_idle"
            r = client.send(args.chat_character, CHAT_TEXTS[i % len(CHAT_TEXTS)])
            result["baseline_chats"].append({"status": r.get("status_code"), "elapsed_ms": r.get("elapsed_ms"),
                                             "user_message_id": r.get("user_message_id")})
            print(f"[chat_B_idle {i+1}] {r.get('status_code')} {r.get('elapsed_ms')}ms")
            # B의 작업(게이트만)이 끝날 때까지 기다려 다음 측정과 겹치지 않게 한다
            probe.phase = "between"
            wait_until(lambda: unfinished(session) == 0, args.job_timeout)
            time.sleep(1.0)

        # 라운드: A(기억) → 추출 중 B(채팅)
        for i in range(args.rounds):
            round_: dict = {"round": i + 1}
            probe.phase = f"chat_A_{i+1}"
            a = client.send(args.memory_character, MEMORY_TEXTS[i])
            round_["A"] = {"status": a.get("status_code"), "elapsed_ms": a.get("elapsed_ms"),
                           "user_message_id": a.get("user_message_id")}
            print(f"[round {i+1}] A {a.get('status_code')} {a.get('elapsed_ms')}ms msg={a.get('user_message_id')}")
            mid = a.get("user_message_id")
            if mid is None:
                round_["error"] = a.get("error")
                result["rounds"].append(round_)
                continue
            # 작업이 queued가 되면 워커가 2초 안에 집는다. 그때부터 done까지가 extract 단계
            probe.phase = f"extract_{i+1}"
            t_queued = time.perf_counter()
            wait_until(lambda: job_status(session, client.member_id, args.memory_character, mid) in ("queued", "running", "done"), 30)
            # 추출이 도는 동안 채팅 B
            time.sleep(1.0)
            b = client.send(args.chat_character, CHAT_TEXTS[(i + args.baseline_chats) % len(CHAT_TEXTS)])
            round_["B"] = {"status": b.get("status_code"), "elapsed_ms": b.get("elapsed_ms"),
                           "user_message_id": b.get("user_message_id")}
            print(f"[round {i+1}] B(추출 중) {b.get('status_code')} {b.get('elapsed_ms')}ms")
            done = wait_until(lambda: job_status(session, client.member_id, args.memory_character, mid) == "done", args.job_timeout)
            round_["A_job_done"] = done
            round_["extract_phase_s"] = round(time.perf_counter() - t_queued, 1)
            session.rollback()
            round_["events_in_scope"] = int(session.execute(text(
                "select count(*) from ai.memory_events where user_id=:u and character_id=:c and deleted_at is null"
            ), {"u": client.member_id, "c": args.memory_character}).scalar_one())
            print(f"[round {i+1}] A 작업 done={done}, 추출 단계 {round_['extract_phase_s']}s, 범위 기억 {round_['events_in_scope']}건")
            probe.phase = "between"
            wait_until(lambda: unfinished(session) == 0, args.job_timeout)
            time.sleep(2.0)
            result["rounds"].append(round_)
        probe.stop()

    result["probe"] = phase_stats(probe.samples, args.stall_ms)
    result["worst"] = worst(probe.samples, 8)
    RESULTS_DIR.mkdir(exist_ok=True)
    out = RESULTS_DIR / f"worker-overlap-{date.today().isoformat()}.json"
    out.write_text(json.dumps({**result, "samples": probe.samples}, ensure_ascii=False, default=str, indent=1), encoding="utf-8")

    print("\n| 단계 | n | p50 | p95 | max | >%dms 횟수 | 막힘 합계 |" % args.stall_ms)
    print("| --- | --- | --- | --- | --- | --- | --- |")
    for phase, st in result["probe"].items():
        if st["n"]:
            print(f"| {phase} | {st['n']} | {st['p50']:.0f}ms | {st['p95']:.0f}ms | {st['max']:.0f}ms | {st['stalls']} | {st['stall_total_ms']:.0f}ms |")
    print("\n가장 느린 탐침:", [(s["phase"], s["ms"]) for s in result["worst"]])
    print("기준 B:", [c["elapsed_ms"] for c in result["baseline_chats"]],
          "/ 추출 중 B:", [r.get("B", {}).get("elapsed_ms") for r in result["rounds"]])
    print("기록:", out)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
