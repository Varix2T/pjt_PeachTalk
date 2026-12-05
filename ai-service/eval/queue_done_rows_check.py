"""끝난 작업이 작업 테이블에 많이 쌓였을 때 큐가 느려지는지 잰다 (S15P31C109-327).

`ai.memory_jobs`는 끝난(done) 작업을 지우지 않는다. 워커는 2초마다 이 테이블에서 할 일을 찾고(claim_next), 채팅은 답변 전에
이 테이블에 작업을 등록한다(register_job). -324에서 밀린 작업 2만 건일 때 집기 쿼리가 테이블 전체를 읽는 실행 계획이었으므로,
몇 달 치 완료 행이 쌓이면 느려질 수 있다. 여기서는 로컬 DB에 가짜 완료 행을 단계별로 넣고 같은 동작의 시간을 잰다.

단계마다 재는 것 (각 --repeat회, 중앙값·p95, ms)
  빈 큐 집기        할 일이 없을 때의 claim_next. 워커가 쉬는 동안 2초마다 도는 비용이다.
  회수              recover_stale. 워커가 주기마다 먼저 부른다.
  1건 집기          큐에 1건만 있을 때의 claim_next. 평소(밀리지 않았을 때)의 집기 비용이다.
  1,000건 중 집기   1,000건이 밀려 있을 때의 claim_next.
  등록              register_job. 채팅 답변 전에 도는 구간이라 사용자가 기다리는 시간에 들어간다.
  미완료 확인       has_unfinished_jobs. 선제발화 확인(-81)이 쓴다.
그리고 빈 큐 집기 쿼리의 실행 계획(어떤 방식으로 읽는가), 테이블·인덱스 크기, (--throughput이면) 워커 1개의 처리량.

가짜 완료 행: 사용자 번호 8,000,001부터 5,000명에게 고르게 나눠 넣는다. 행 크기는 운영 완료 행과 비슷하게 맞춘다
(result JSON 약 0.5KB, payload는 비움). 만든 시각은 최근 90일에 흩어 놓는다. 측정이 끝나면 지운다(--keep이면 남김).

실행 (ai-service 폴더, 로컬 DB만):

    python eval/queue_done_rows_check.py --done-rows 0,10000 --repeat 10           # 도구 점검(1분 안쪽)
    python eval/queue_done_rows_check.py --throughput                              # 0·10만·100만 건, 약 10분
    python eval/queue_done_rows_check.py --cleanup-only                            # 남은 가짜 행만 지운다

결과: 표준 출력(markdown 표) + `eval/results/queue-done-rows-<날짜>.json`(git 제외).
"""

from __future__ import annotations

import argparse
import json
import os
import subprocess
import sys
import time
from datetime import date, datetime, timezone
from pathlib import Path

from sqlalchemy import create_engine, text
from sqlalchemy.orm import Session

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT))

os.environ["MEMORY_TIMING_FILE"] = ""  # 이 도구의 작업 등록이 지연 측정 기록(-238)에 섞이지 않게

from app.core.config import get_settings  # noqa: E402
from app.memory import jobs  # noqa: E402
from app.memory.schemas import ExtractionInput, SourceMessage  # noqa: E402
from eval.run_eval import is_local_database  # noqa: E402
from eval.worker_throughput import clean_test_rows, percentile  # noqa: E402

RESULTS_DIR = ROOT / "eval" / "results"
DONE_USER_BASE = 8_000_001  # 가짜 완료 행의 사용자 번호 시작
DONE_USERS = 5_000
PROBE_USER_BASE = 9_101  # 집기·등록을 재는 가짜 사용자(worker_throughput과 같은 범위)
PROBE_USERS = 1_000
# 운영 완료 행의 result와 비슷한 크기(약 0.5KB)의 내용
DONE_RESULT = json.dumps(
    {
        "attempt": 1, "stage": "extract", "gate": {"has_memory": True, "raw": "예"},
        "presented_event_ids": [101, 102, 103], "rejected": [], "held": [],
        "applied": ["create event 12345 (preference)"],
        "usage": [
            {"stage": "gate", "model": "gpt-5.6-luna", "prompt_tokens": 300, "completion_tokens": 4, "elapsed_ms": 1700, "ok": True, "error": None},
            {"stage": "extract", "model": "claude-sonnet-4-6", "prompt_tokens": 1850, "completion_tokens": 210, "elapsed_ms": 3000, "ok": True, "error": None},
        ],
    },
    ensure_ascii=False,
)
CLAIM_SQL = """
SELECT j.id FROM ai.memory_jobs j
WHERE (j.status = 'queued' OR (j.status = 'retry' AND j.next_retry_at IS NOT NULL AND j.next_retry_at <= now()))
  AND NOT EXISTS (SELECT 1 FROM ai.memory_jobs e WHERE e.user_id = j.user_id AND e.character_id = j.character_id
                  AND e.source_message_id < j.source_message_id AND e.status <> 'done')
ORDER BY j.created_at, j.id LIMIT 1 FOR UPDATE OF j SKIP LOCKED
"""


def _input(user_id: int, message_id: int) -> ExtractionInput:
    return ExtractionInput(
        user_id=user_id, character_id=1,
        message=SourceMessage(message_id=message_id, text="ㅋㅋㅋ", at=datetime.now(timezone.utc)),
    )


def add_done_rows(engine, start: int, end: int) -> None:
    """가짜 완료 행을 start번째부터 end번째 전까지 넣는다. 10만 건씩 끊어 넣는다."""
    with engine.begin() as connection:
        for chunk_start in range(start, end, 100_000):
            chunk_end = min(chunk_start + 100_000, end)
            connection.execute(
                text(
                    "INSERT INTO ai.memory_jobs (user_id, character_id, source_message_id, status, attempts, result, created_at, updated_at) "
                    "SELECT CAST(:base AS bigint) + (g % CAST(:users AS bigint)), 1, 1000 + (g / CAST(:users AS bigint)), "
                    "       'done', 1, CAST(:result AS jsonb), "
                    "       stamp, stamp + interval '8 seconds' "
                    "FROM (SELECT g, now() - (random() * 90 || ' days')::interval AS stamp FROM generate_series(CAST(:start AS bigint), CAST(:end AS bigint)) g) s"
                ),
                {"base": DONE_USER_BASE, "users": DONE_USERS, "result": DONE_RESULT, "start": chunk_start, "end": chunk_end - 1},
            )
            print(f"  완료 행 {chunk_end:,}건까지 넣음", flush=True)


def vacuum_analyze(engine) -> None:
    with engine.connect().execution_options(isolation_level="AUTOCOMMIT") as connection:
        connection.execute(text("VACUUM ANALYZE ai.memory_jobs"))


def remove_done_rows(engine) -> None:
    with engine.begin() as connection:
        connection.execute(
            text("DELETE FROM ai.memory_jobs WHERE user_id BETWEEN :lo AND :hi"),
            {"lo": DONE_USER_BASE, "hi": DONE_USER_BASE + DONE_USERS - 1},
        )
    vacuum_analyze(engine)


def timed(fn, repeat: int) -> dict:
    samples = []
    for _ in range(repeat):
        started = time.perf_counter()
        fn()
        samples.append((time.perf_counter() - started) * 1000)
    return {"p50": percentile(samples, 0.5), "p95": percentile(samples, 0.95), "max": max(samples)}


def measure(engine, repeat: int) -> dict:
    """지금 테이블 상태에서 동작별 시간을 잰다. 재는 데 쓴 가짜 사용자의 행은 끝에 지운다."""
    lo, hi = PROBE_USER_BASE, PROBE_USER_BASE + PROBE_USERS - 1
    out: dict = {}
    with Session(engine) as session:
        clean_test_rows(session, lo, hi)
        jobs.claim_next(session)  # 첫 호출의 준비 비용(연결·문장 준비)을 재는 값에서 뺀다

        out["claim_empty"] = timed(lambda: jobs.claim_next(session), repeat)
        out["recover"] = timed(lambda: jobs.recover_stale(session), repeat)

        # 큐에 1건만 있을 때: 넣고 → 집는 시간만 재고 → 지운다
        samples = []
        for i in range(repeat):
            job = jobs.register_job(session, _input(lo + i, 101))
            jobs.mark_queued(session, job.id)
            started = time.perf_counter()
            claimed = jobs.claim_next(session)
            samples.append((time.perf_counter() - started) * 1000)
            assert claimed is not None and claimed.id == job.id, "방금 넣은 작업이 집히지 않았다"
        out["claim_one"] = {"p50": percentile(samples, 0.5), "p95": percentile(samples, 0.95), "max": max(samples)}
        clean_test_rows(session, lo, hi)

        # 등록(채팅 답변 전 구간)과 미완료 확인
        counter = iter(range(10_000))
        out["register"] = timed(lambda: jobs.register_job(session, _input(lo + next(counter), 101)), repeat)
        out["unfinished"] = timed(lambda: jobs.has_unfinished_jobs(session, lo, 1), repeat)
        session.rollback()
        clean_test_rows(session, lo, hi)

        # 1,000건이 밀려 있을 때
        for i in range(PROBE_USERS):
            job = jobs.register_job(session, _input(lo + i, 101))
        session.execute(
            text("UPDATE ai.memory_jobs SET status = 'queued' WHERE user_id BETWEEN :lo AND :hi AND status = 'registered'"),
            {"lo": lo, "hi": hi},
        )
        session.commit()
        out["claim_backlog"] = timed(lambda: jobs.claim_next(session), repeat)
        clean_test_rows(session, lo, hi)

        plan = [row[0] for row in session.execute(text("EXPLAIN (ANALYZE, COSTS OFF, TIMING OFF) " + CLAIM_SQL)).all()]
        session.rollback()
        out["plan_empty"] = plan
        size = session.execute(
            text(
                "SELECT count(*), pg_total_relation_size('ai.memory_jobs'), pg_relation_size('ai.memory_jobs'), "
                "pg_indexes_size('ai.memory_jobs') FROM ai.memory_jobs"
            )
        ).one()
        session.rollback()
        out["rows"], out["total_bytes"], out["table_bytes"], out["index_bytes"] = (int(v) for v in size)
    return out


def worker_throughput(level: int) -> float | None:
    """worker_throughput.py를 모델 호출 없는 글 2,000건·워커 1개로 돌리고 시간당 처리량을 읽는다."""
    tag = f"done-{level}"
    completed = subprocess.run(
        [sys.executable, "eval/worker_throughput.py", "--mix", "rule", "--users", "1000", "--messages", "2",
         "--workers", "1", "--tag", tag],
        cwd=ROOT, env={**os.environ, "PYTHONUTF8": "1"}, capture_output=True, text=True, encoding="utf-8",
    )
    path = RESULTS_DIR / f"worker-throughput-{date.today().isoformat()}-fake-{tag}.json"
    if completed.returncode != 0 or not path.exists():
        print(f"!! 처리량 측정 실패(exit {completed.returncode}): {completed.stderr[-300:]}", file=sys.stderr)
        return None
    return json.loads(path.read_text(encoding="utf-8"))["rounds"][0]["per_hour"]


def _ms(stat: dict) -> str:
    return f"{stat['p50']:.1f} ({stat['p95']:.1f})"


def _scan(plan: list[str]) -> str:
    """실행 계획에서 작업 테이블을 읽는 방식만 뽑는다."""
    kinds = []
    for line in plan:
        for kind in ("Seq Scan", "Bitmap Heap Scan", "Index Scan", "Index Only Scan"):
            if kind in line and "memory_jobs" in line:
                index = line.split(" using ")[1].split(" on ")[0] if " using " in line else ""
                kinds.append(f"{kind}{' ' + index if index else ''}")
    execution = next((line.strip() for line in plan if line.strip().startswith("Execution Time")), "")
    return "; ".join(dict.fromkeys(kinds)) + (f" / {execution}" if execution else "")


def render(levels: list[dict], repeat: int) -> str:
    lines = [
        f"## 완료 작업 누적 시 큐 속도 ({date.today().isoformat()})", "",
        f"시간은 ms, 중앙값 (p95), 각 {repeat}회. 가짜 완료 행은 사용자 {DONE_USERS:,}명에게 고르게 나눠 넣었다.", "",
        "| 완료 행 | 테이블 + 인덱스 크기 | 빈 큐 집기 | 회수 | 1건 집기 | 1,000건 중 집기 | 등록 | 미완료 확인 | 워커 1개 처리량 (시간당) |",
        "| ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |",
    ]
    for level in levels:
        m = level["measure"]
        per_hour = f"{level['per_hour']:,.0f}건" if level.get("per_hour") else "-"
        lines.append(
            f"| {level['done_rows']:,} | {m['table_bytes'] / 1e6:,.0f}MB + {m['index_bytes'] / 1e6:,.0f}MB | {_ms(m['claim_empty'])} | "
            f"{_ms(m['recover'])} | {_ms(m['claim_one'])} | {_ms(m['claim_backlog'])} | {_ms(m['register'])} | {_ms(m['unfinished'])} | {per_hour} |"
        )
    lines += ["", "### 빈 큐 집기 쿼리가 작업 테이블을 읽는 방식", "", "| 완료 행 | 읽는 방식 / 실행 시간 |", "| ---: | --- |"]
    for level in levels:
        lines.append(f"| {level['done_rows']:,} | {_scan(level['measure']['plan_empty'])} |")
    return "\n".join(lines)


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("--done-rows", default="0,100000,1000000", help="가짜 완료 행 수 단계. 쉼표로 구분, 오름차순")
    parser.add_argument("--repeat", type=int, default=30, help="동작별 반복 횟수")
    parser.add_argument("--throughput", action="store_true", help="단계마다 워커 1개 처리량도 잰다(단계당 약 2분)")
    parser.add_argument("--keep", action="store_true", help="끝난 뒤 가짜 완료 행을 지우지 않는다")
    parser.add_argument("--cleanup-only", action="store_true", help="가짜 완료 행만 지우고 끝낸다")
    args = parser.parse_args()

    levels_wanted = [int(part) for part in args.done_rows.split(",") if part.strip()]
    if levels_wanted != sorted(levels_wanted) or min(levels_wanted) < 0 or args.repeat < 3:
        parser.error("--done-rows는 0 이상 오름차순, --repeat는 3 이상이어야 한다.")

    get_settings.cache_clear()
    settings = get_settings()
    if not settings.database_url or not is_local_database(settings.database_url):
        print("로컬 DB가 아니어서 실행하지 않는다(가짜 행을 넣고 지운다).", file=sys.stderr)
        return 2
    engine = create_engine(settings.database_url)
    remove_done_rows(engine)  # 이전 실행이 남긴 가짜 행부터 지운다
    if args.cleanup_only:
        print("가짜 완료 행을 지웠다.")
        return 0

    levels: list[dict] = []
    inserted = 0
    try:
        for wanted in levels_wanted:
            if wanted > inserted:
                add_done_rows(engine, inserted, wanted)
                inserted = wanted
            vacuum_analyze(engine)
            print(f"[완료 행 {wanted:,}건] 재는 중", flush=True)
            level = {"done_rows": wanted, "measure": measure(engine, args.repeat)}
            if args.throughput:
                level["per_hour"] = worker_throughput(wanted)
            levels.append(level)
    finally:
        if not args.keep:
            remove_done_rows(engine)

    report = render(levels, args.repeat)
    RESULTS_DIR.mkdir(exist_ok=True)
    out = RESULTS_DIR / f"queue-done-rows-{date.today().isoformat()}.json"
    out.write_text(json.dumps({"args": vars(args), "levels": levels}, ensure_ascii=False, indent=1), encoding="utf-8")
    print()
    print(report)
    print(f"\n원본: {out}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
