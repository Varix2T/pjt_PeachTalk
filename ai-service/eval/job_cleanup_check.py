"""끝난 작업 기록 정리가 얼마나 걸리고, 도는 동안 큐가 느려지는지 잰다 (S15P31C109-393).

정리(app/memory/job_cleanup.py)는 보관 기간이 지난 done 행을 조금씩 나눠 지운다. 여기서는 로컬 DB에 가짜 done 행을 넣고
  1) 지우는 데 걸리는 시간(묶음 1번, 전체)
  2) 지우는 동안 채팅의 작업 등록(register_job)과 워커의 집기(claim_next)가 느려지는가
  3) 보관 기간 안의 행은 그대로 남는가, 지운 뒤 테이블 크기는 어떻게 되는가
를 묶음 크기별로 잰다. 묶음 크기를 정하는 근거를 만드는 도구다.

가짜 행: 사용자 번호 8,300,001부터 5,000명. 오래된 행(끝난 지 100~200일)과 최근 행(0~80일)을 따로 넣는다.
행 크기는 -327과 같게 맞춘다(result 약 0.5KB, payload 비움). 끝나면 지운다(--keep이면 남김).

실행 (ai-service 폴더, 로컬 DB만. GMS 호출 없음):

    python eval/job_cleanup_check.py --old 2000 --recent 2000 --batches 500          # 도구 점검
    python eval/job_cleanup_check.py                                                 # 오래된 10만 + 최근 10만, 묶음 1,000·10,000·전부
    python eval/job_cleanup_check.py --cleanup-only                                  # 남은 가짜 행만 지운다

결과: 표준 출력(markdown 표) + `eval/results/job-cleanup-<날짜>.json`(git 제외).
"""

from __future__ import annotations

import argparse
import json
import os
import sys
import threading
import time
from datetime import date, datetime, timedelta, timezone
from pathlib import Path

from sqlalchemy import create_engine, text
from sqlalchemy.orm import Session

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT))

os.environ["MEMORY_TIMING_FILE"] = ""  # 이 도구의 작업 등록이 지연 측정 기록(-238)에 섞이지 않게

from app.core.config import get_settings  # noqa: E402
from app.memory import job_cleanup, jobs  # noqa: E402
from eval.queue_done_rows_check import DONE_RESULT, _input, vacuum_analyze  # noqa: E402
from eval.run_eval import is_local_database  # noqa: E402
from eval.worker_throughput import clean_test_rows, percentile  # noqa: E402

RESULTS_DIR = ROOT / "eval" / "results"
FAKE_USER_BASE = 8_300_001
FAKE_USERS = 5_000
PROBE_USER_BASE = 9_101  # 등록·집기를 재는 가짜 사용자(worker_throughput과 같은 범위)
PROBE_USERS = 1_000
RETENTION_DAYS = 90
PICK_SQL = """
SELECT id FROM ai.memory_jobs
WHERE status = 'done' AND created_at < :cutoff AND updated_at < :cutoff
ORDER BY created_at LIMIT 1000 FOR UPDATE SKIP LOCKED
"""


def add_rows(engine, count: int, message_base: int, min_days: int, max_days: int) -> None:
    """끝난 지 min_days~max_days일 된 가짜 done 행을 count건 넣는다."""
    with engine.begin() as connection:
        for start in range(0, count, 100_000):
            end = min(start + 100_000, count)
            connection.execute(
                text(
                    "INSERT INTO ai.memory_jobs (user_id, character_id, source_message_id, status, attempts, result, created_at, updated_at) "
                    "SELECT CAST(:base AS bigint) + (g % CAST(:users AS bigint)), 1, CAST(:message_base AS bigint) + (g / CAST(:users AS bigint)), "
                    "       'done', 1, CAST(:result AS jsonb), stamp - interval '8 seconds', stamp "
                    "FROM (SELECT g, now() - (CAST(:lo AS float) + random() * CAST(:span AS float)) * interval '1 day' AS stamp "
                    "      FROM generate_series(CAST(:start AS bigint), CAST(:end AS bigint)) g) s"
                ),
                {"base": FAKE_USER_BASE, "users": FAKE_USERS, "message_base": message_base, "result": DONE_RESULT,
                 "lo": min_days, "span": max_days - min_days, "start": start, "end": end - 1},
            )


def remove_fake_rows(engine) -> None:
    with engine.begin() as connection:
        connection.execute(
            text("DELETE FROM ai.memory_jobs WHERE user_id BETWEEN :lo AND :hi"),
            {"lo": FAKE_USER_BASE, "hi": FAKE_USER_BASE + FAKE_USERS - 1},
        )
    with Session(engine) as session:
        clean_test_rows(session, PROBE_USER_BASE, PROBE_USER_BASE + PROBE_USERS - 1)
    vacuum_analyze(engine)


def sizes(engine) -> dict:
    with engine.connect() as connection:
        row = connection.execute(
            text(
                "SELECT count(*), pg_relation_size('ai.memory_jobs'), pg_indexes_size('ai.memory_jobs'), "
                "count(*) FILTER (WHERE user_id BETWEEN :lo AND :hi AND updated_at < now() - interval '90 days'), "
                "count(*) FILTER (WHERE user_id BETWEEN :lo AND :hi AND updated_at >= now() - interval '90 days') "
                "FROM ai.memory_jobs"
            ),
            {"lo": FAKE_USER_BASE, "hi": FAKE_USER_BASE + FAKE_USERS - 1},
        ).one()
    return dict(zip(("rows", "table_bytes", "index_bytes", "fake_old", "fake_recent"), (int(v) for v in row)))


def stat(samples: list[float]) -> dict:
    if not samples:
        return {"n": 0, "p50": None, "p95": None, "max": None}
    return {"n": len(samples), "p50": percentile(samples, 0.5), "p95": percentile(samples, 0.95), "max": max(samples)}


class Probe:
    """작업 등록과 1건 집기를 번갈아 재는 측정기. 사용자 번호를 돌려 쓰며 잰 행은 끝에 지운다."""

    def __init__(self, engine) -> None:
        self.session = Session(engine)
        self.lo = PROBE_USER_BASE
        self.turn = 0
        clean_test_rows(self.session, self.lo, self.lo + PROBE_USERS - 1)
        jobs.claim_next(self.session)  # 첫 호출의 준비 비용을 재는 값에서 뺀다

    def once(self) -> tuple[float, float]:
        """(등록 ms, 집기 ms). 넣은 작업을 바로 집어 큐에 남기지 않는다."""
        self.turn += 1
        given = _input(self.lo + self.turn % PROBE_USERS, 100 + self.turn // PROBE_USERS)
        started = time.perf_counter()
        job = jobs.register_job(self.session, given)
        registered = (time.perf_counter() - started) * 1000
        jobs.mark_queued(self.session, job.id)
        started = time.perf_counter()
        claimed = jobs.claim_next(self.session)
        claim = (time.perf_counter() - started) * 1000
        assert claimed is not None, "방금 넣은 작업이 집히지 않았다"
        return registered, claim

    def close(self) -> None:
        self.session.rollback()
        clean_test_rows(self.session, self.lo, self.lo + PROBE_USERS - 1)
        self.session.close()


def run_level(engine, old: int, recent: int, batch: int, idle_repeat: int) -> dict:
    """가짜 행을 넣고 → 쉬는 동안의 등록·집기를 재고 → 정리를 다른 스레드에서 돌리며 같은 것을 다시 잰다."""
    remove_fake_rows(engine)
    add_rows(engine, old, 1_000, 100, 200)
    add_rows(engine, recent, 500_000, 0, 80)
    vacuum_analyze(engine)
    before = sizes(engine)
    cutoff = datetime.now(timezone.utc) - timedelta(days=RETENTION_DAYS)

    with engine.connect() as connection:
        plan = [row[0] for row in connection.execute(text("EXPLAIN (COSTS OFF) " + PICK_SQL), {"cutoff": cutoff}).all()]

    probe = Probe(engine)
    idle = [probe.once() for _ in range(idle_repeat)]

    batch_ms: list[float] = []
    deleted = 0
    finished = threading.Event()

    def sweep() -> None:
        nonlocal deleted
        with Session(engine) as session:
            while True:
                started = time.perf_counter()
                changed = job_cleanup.delete_old_done(session, cutoff, batch)
                batch_ms.append((time.perf_counter() - started) * 1000)
                deleted += changed
                if changed < batch:
                    break
        finished.set()

    started = time.perf_counter()
    thread = threading.Thread(target=sweep)
    thread.start()
    during: list[tuple[float, float]] = []
    while not finished.is_set():
        during.append(probe.once())
    thread.join()
    total_seconds = time.perf_counter() - started
    probe.close()

    after = sizes(engine)
    vacuum_analyze(engine)
    after_vacuum = sizes(engine)
    return {
        "batch": batch, "old": old, "recent": recent, "deleted": deleted, "total_seconds": total_seconds,
        "batch_ms": stat(batch_ms), "batches": len(batch_ms),
        "idle_register": stat([r for r, _ in idle]), "idle_claim": stat([c for _, c in idle]),
        "during_register": stat([r for r, _ in during]), "during_claim": stat([c for _, c in during]),
        "before": before, "after": after, "after_vacuum": after_vacuum, "plan": plan,
    }


def _ms(value: dict) -> str:
    if not value["n"]:
        return "잰 것 없음"
    return f"{value['p50']:.1f} ({value['p95']:.1f} / {value['max']:.1f})"


def _mb(value: int) -> str:
    return f"{value / 1024 / 1024:.0f}MB"


def render(levels: list[dict]) -> str:
    lines = [
        "시간은 ms, 중앙값 (p95 / 최대).",
        "",
        "| 묶음 크기 | 지운 행 | 전체 시간 | 묶음 1번 | 등록: 쉴 때 | 등록: 정리 중 | 집기: 쉴 때 | 집기: 정리 중 | 정리 중 잰 횟수 |",
        "| ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |",
    ]
    for level in levels:
        lines.append(
            f"| {level['batch']:,} | {level['deleted']:,} | {level['total_seconds']:.1f}초 | {_ms(level['batch_ms'])} | "
            f"{_ms(level['idle_register'])} | {_ms(level['during_register'])} | {_ms(level['idle_claim'])} | "
            f"{_ms(level['during_claim'])} | {level['during_register']['n']:,} |"
        )
    lines += ["", "| 묶음 크기 | 정리 전 (테이블 + 인덱스) | 정리 직후 | VACUUM 뒤 | 남은 최근 행 | 남은 오래된 행 |", "| ---: | ---: | ---: | ---: | ---: | ---: |"]
    for level in levels:
        b, a, v = level["before"], level["after"], level["after_vacuum"]
        lines.append(
            f"| {level['batch']:,} | {_mb(b['table_bytes'])} + {_mb(b['index_bytes'])} | {_mb(a['table_bytes'])} + {_mb(a['index_bytes'])} | "
            f"{_mb(v['table_bytes'])} + {_mb(v['index_bytes'])} | {a['fake_recent']:,} / {level['recent']:,} | {a['fake_old']:,} |"
        )
    lines += ["", "지울 행을 고르는 쿼리의 실행 계획:", "```", *levels[0]["plan"], "```"]
    return "\n".join(lines)


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("--old", type=int, default=100_000, help="보관 기간이 지난 가짜 done 행 수")
    parser.add_argument("--recent", type=int, default=100_000, help="보관 기간 안의 가짜 done 행 수")
    parser.add_argument("--batches", default="1000,10000,0", help="비교할 묶음 크기들(쉼표). 0이면 한 번에 전부")
    parser.add_argument("--idle-repeat", type=int, default=100, help="정리 전에 등록·집기를 재는 횟수")
    parser.add_argument("--keep", action="store_true", help="끝난 뒤 가짜 행을 남긴다")
    parser.add_argument("--cleanup-only", action="store_true", help="남은 가짜 행만 지우고 끝낸다")
    args = parser.parse_args()

    url = get_settings().database_url
    if not url or not is_local_database(url):
        print("로컬 DB가 아니면 실행하지 않는다(DATABASE_URL 확인).")
        return 1
    engine = create_engine(url)
    if args.cleanup_only:
        remove_fake_rows(engine)
        print("가짜 행을 지웠다.")
        return 0

    with Session(engine) as session:  # 이 도구가 가짜가 아닌 행을 지우지 않게 미리 확인한다
        real = session.execute(
            text("SELECT count(*) FROM ai.memory_jobs WHERE status = 'done' AND updated_at < now() - interval '90 days' "
                 "AND user_id NOT BETWEEN :lo AND :hi"),
            {"lo": FAKE_USER_BASE, "hi": FAKE_USER_BASE + FAKE_USERS - 1},
        ).scalar()
    if real:
        print(f"로컬 DB에 90일 지난 실제 done 행이 {real}건 있다. 이 도구가 함께 지우게 되므로 멈춘다.")
        return 1

    levels = []
    try:
        for raw in args.batches.split(","):
            batch = int(raw) or args.old + 1  # 0이면 한 번에 전부
            print(f"묶음 {batch:,}건으로 측정 중...", flush=True)
            levels.append(run_level(engine, args.old, args.recent, batch, args.idle_repeat))
    finally:
        if not args.keep:
            remove_fake_rows(engine)

    print(render(levels))
    RESULTS_DIR.mkdir(parents=True, exist_ok=True)
    path = RESULTS_DIR / f"job-cleanup-{date.today().isoformat()}.json"
    path.write_text(json.dumps({"levels": levels}, ensure_ascii=False, indent=2), encoding="utf-8")
    print(f"\n원본: {path}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
