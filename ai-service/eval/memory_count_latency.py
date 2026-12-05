"""한 사용자의 기억이 많이 쌓였을 때 답변 전 기억 조회가 얼마나 느려지는지 잰다 (S15P31C109-384).

답변 전 조회(`app/memory/context.py`의 get_context)는 채팅마다 그 사용자×캐릭터의 살아 있는 기억을 전부 읽고(load_candidates),
10건을 넘으면 질문과의 거리를 재는 SQL을 한 번 더 돌린다(search_similar). 벡터 전용 색인은 없고 그 사용자의 기억만 하나씩 잰다.
코드에는 "사용자×캐릭터 단위라 행 수가 작다"는 가정만 있어서, 여기서는 로컬 DB에 가짜 기억을 단계별로 넣고 실제 함수의 시간을 잰다.

단계마다 재는 것 (각 --repeat회, 중앙값·p95, ms. 요청마다 새 세션을 쓰는 운영과 같게 표본마다 새 세션)
  전부 읽기          load_candidates. 채팅마다 항상 돈다.
  벡터 열 빼고 읽기  같은 조건의 SQL에서 벡터 열(embedding)만 빼고 읽는다. 지금 코드에는 없는 참고용 비교다.
  거리 계산          search_similar(가까운 순 30건). 기억이 10건을 넘을 때만 돈다.
  조회 전체          get_context. 임베딩 호출은 0초짜리 가짜로 바꾼다(실제 호출 시간은 건수와 무관, -265에서 약 0.5초).
그리고 두 SQL이 테이블을 읽는 방식(실행 계획)과 DB 안에서만 걸린 시간, 테이블·색인 크기.

가짜 기억: 재는 사용자는 번호 7,000,001(캐릭터 1), 배경 사용자는 7,100,001부터 한 사람당 100건씩. 벡터는 무작위 1,536칸이라
GMS를 부르지 않는다. 문장 길이(약 35자)와 근거(evidence) 크기는 운영 행과 비슷하게 맞춘다. 재는 사용자의 처음 2건은 시간 창 안
일정이다. 무작위 벡터끼리는 거리가 전부 1.0 근처라 거리 하한(0.70)에 다 걸리므로, 이 도구는 하한을 풀어(2.0) 가까운 30건이
모두 후보가 되고 예산 10건이 꽉 차는 쪽(느린 쪽)으로 잰다. 측정이 끝나면 지운다(--keep이면 남김).

실행 (ai-service 폴더, 로컬 DB만):

    python eval/memory_count_latency.py --counts 10,100 --background 0 --repeat 5      # 도구 점검(1분 안쪽)
    python eval/memory_count_latency.py                                                # 본 측정, 몇 분
    python eval/memory_count_latency.py --cleanup-only                                 # 남은 가짜 행만 지운다

결과: 표준 출력(markdown 표) + `eval/results/memory-count-latency-<날짜>.json`(git 제외).
"""

from __future__ import annotations

import argparse
import json
import os
import random
import sys
import time
from datetime import date
from pathlib import Path

from sqlalchemy import create_engine, select, text
from sqlalchemy.orm import Session, defer

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT))

os.environ["MEMORY_TIMING_FILE"] = ""  # 이 도구의 조회가 지연 측정 기록(-238)에 섞이지 않게
os.environ["MEMORY_SEARCH_MAX_DISTANCE"] = "2.0"  # 무작위 벡터는 전부 하한 밖이라, 30건이 다 후보가 되는 느린 쪽으로 잰다

from app.core.config import get_settings  # noqa: E402
from app.memory import context  # noqa: E402
from app.memory.models import EMBEDDING_DIMENSIONS, MemoryEvent, MemoryVersion  # noqa: E402
from app.memory.schemas import ContextRequest  # noqa: E402
from app.memory.service import search_similar  # noqa: E402
from eval.run_eval import is_local_database  # noqa: E402
from eval.worker_throughput import percentile  # noqa: E402

RESULTS_DIR = ROOT / "eval" / "results"
PROBE_USER = 7_000_001  # 시간을 재는 가짜 사용자
BACKGROUND_USER_BASE = 7_100_001  # 배경(다른 사용자) 기억의 사용자 번호 시작
BACKGROUND_PER_USER = 100
FAKE_USER_LO, FAKE_USER_HI = 7_000_001, 7_999_999  # 지울 때 쓰는 범위
CHARACTER_ID = 1
WINDOW_SCHEDULES = 2  # 재는 사용자의 처음 2건은 시간 창 안 일정
CONTENT = "사용자는 주말마다 집 근처 공원에서 한 시간쯤 달리기를 함"
EVIDENCE = json.dumps([{"role": "user", "quote": "나 요즘 주말마다 집 근처 공원에서 한 시간쯤 뛰어"}], ensure_ascii=False)
QUERY = "나 주말에 보통 뭐 한다고 했지?"

INSERT_SQL = """
WITH ev AS (
  INSERT INTO ai.memory_events (user_id, character_id, kind, event_key, last_source_message_id)
  SELECT CAST(:base AS bigint) + (g / CAST(:per_user AS bigint)), :character,
         CASE WHEN g % CAST(:per_user AS bigint) < :schedules THEN 'schedule' ELSE 'fact' END,
         'fake-' || g, 1000 + g
  FROM generate_series(CAST(:start AS bigint), CAST(:end AS bigint)) g
  RETURNING id, kind, last_source_message_id
)
INSERT INTO ai.memory_versions
  (event_id, version, content, event_date, version_status, event_state, source_message_id, evidence, embedding, embedding_model)
SELECT id, 1, :content || ' (' || last_source_message_id || ')',
       CASE WHEN kind = 'schedule' THEN current_date + 2 END,
       'current', CASE WHEN kind = 'schedule' THEN 'scheduled' END,
       last_source_message_id, CAST(:evidence AS jsonb),
       -- WHERE에서 바깥 행을 참조해야 행마다 새 무작위 벡터가 만들어진다(없으면 한 번 만든 벡터를 전부에 쓴다)
       (SELECT array_agg(random() - 0.5) FROM generate_series(1, :dims) WHERE ev.id IS NOT NULL)::vector, 'fake-random'
FROM ev
"""
# 실행 계획을 볼 때 쓰는, 서비스 코드와 같은 조건의 SQL
LOAD_SQL = """
SELECT e.*, v.* FROM ai.memory_events e JOIN ai.memory_versions v ON v.event_id = e.id
WHERE e.user_id = :user AND e.character_id = :character AND e.deleted_at IS NULL AND v.version_status = 'current'
ORDER BY e.id
"""
SEARCH_SQL = """
SELECT e.*, v.*, v.embedding <=> CAST(:q AS vector) AS distance
FROM ai.memory_events e JOIN ai.memory_versions v ON v.event_id = e.id
WHERE e.user_id = :user AND e.character_id = :character AND e.deleted_at IS NULL AND v.version_status = 'current'
  AND v.embedding IS NOT NULL
ORDER BY distance, e.last_source_message_id DESC, e.id LIMIT 30
"""
MEMORY_TABLES = ("memory_events", "memory_versions")


class InstantEmbedder:
    """GMS를 부르지 않고 미리 만든 벡터를 바로 돌려준다. 임베딩 호출 시간을 재는 값에서 뺀다."""

    model = "fake-random"

    def __init__(self, vector: list[float]) -> None:
        self._vector = vector

    def embed(self, texts: list[str]) -> list[list[float]]:
        return [self._vector for _ in texts]


def parse_levels(raw: str, minimum: int) -> list[int]:
    """'10,100,1000' → [10, 100, 1000]. 오름차순이고 minimum 이상이어야 한다."""
    levels = [int(part) for part in raw.split(",") if part.strip()]
    if not levels or levels != sorted(set(levels)) or levels[0] < minimum:
        raise ValueError(f"{minimum} 이상의 서로 다른 수를 오름차순으로 적어야 한다: {raw!r}")
    return levels


def random_vector(seed: int) -> list[float]:
    rng = random.Random(seed)
    return [rng.uniform(-0.5, 0.5) for _ in range(EMBEDDING_DIMENSIONS)]


def add_rows(engine, base: int, per_user: int, start: int, end: int, schedules: int) -> None:
    """가짜 기억을 start번째부터 end번째 전까지 넣는다. 2만 건씩 끊어 넣는다(벡터를 DB가 만들어 한 번에 많이 넣으면 느리다)."""
    for chunk_start in range(start, end, 20_000):
        chunk_end = min(chunk_start + 20_000, end)
        with engine.begin() as connection:
            connection.execute(
                text(INSERT_SQL),
                {
                    "base": base, "per_user": per_user, "character": CHARACTER_ID, "schedules": schedules,
                    "start": chunk_start, "end": chunk_end - 1, "content": CONTENT, "evidence": EVIDENCE,
                    "dims": EMBEDDING_DIMENSIONS,
                },
            )
        if end - start > 20_000:
            print(f"  배경 기억 {chunk_end:,}건까지 넣음", flush=True)


def vacuum_analyze(engine) -> None:
    with engine.connect().execution_options(isolation_level="AUTOCOMMIT") as connection:
        for table in MEMORY_TABLES:
            connection.execute(text(f"VACUUM ANALYZE ai.{table}"))


def remove_rows(engine, lo: int = FAKE_USER_LO, hi: int = FAKE_USER_HI) -> None:
    """가짜 사용자 범위의 기억을 지운다. 버전은 사건을 지우면 같이 지워진다(ON DELETE CASCADE)."""
    with engine.begin() as connection:
        connection.execute(text("DELETE FROM ai.memory_events WHERE user_id BETWEEN :lo AND :hi"), {"lo": lo, "hi": hi})
    vacuum_analyze(engine)


def timed(engine, fn, repeat: int) -> dict:
    """fn(session)을 repeat번 재고 중앙값·p95·최댓값(ms)을 돌려준다. 표본마다 새 세션을 써서 이미 읽은 객체를 재사용하지 않게 한다."""
    samples = []
    for _ in range(repeat + 1):
        with Session(engine) as session:
            session.execute(text("SELECT 1"))  # 연결을 잡는 시간은 재는 값에서 뺀다
            started = time.perf_counter()
            fn(session)
            samples.append((time.perf_counter() - started) * 1000)
    samples = samples[1:]  # 첫 호출의 준비 비용(문장 준비·캐시)을 뺀다
    return {"p50": percentile(samples, 0.5), "p95": percentile(samples, 0.95), "max": max(samples)}


def load_without_vector(session: Session) -> int:
    """load_candidates와 같은 조건에서 벡터 열만 빼고 읽는다(참고용). 읽은 행 수를 돌려준다."""
    rows = session.execute(
        select(MemoryEvent, MemoryVersion)
        .join(MemoryVersion, MemoryVersion.event_id == MemoryEvent.id)
        .where(
            MemoryEvent.user_id == PROBE_USER,
            MemoryEvent.character_id == CHARACTER_ID,
            MemoryEvent.deleted_at.is_(None),
            MemoryVersion.version_status == "current",
        )
        .options(defer(MemoryVersion.embedding))
        .order_by(MemoryEvent.id)
    ).all()
    return len(rows)


def explain(session: Session, sql: str, params: dict) -> list[str]:
    lines = [row[0] for row in session.execute(text("EXPLAIN (ANALYZE, COSTS OFF, TIMING OFF) " + sql), params).all()]
    session.rollback()
    return lines


def scan_summary(plan: list[str]) -> dict:
    """실행 계획에서 기억 테이블을 읽는 방식과 DB 안 실행 시간(ms)만 뽑는다."""
    kinds = []
    for line in plan:
        if "Bitmap Index Scan" in line:  # Bitmap Heap Scan의 아랫줄. 같은 읽기를 두 번 세지 않는다
            continue
        for kind in ("Seq Scan", "Bitmap Heap Scan", "Index Only Scan", "Index Scan"):
            if kind in line and "memory_" in line:
                index = line.split(" using ")[1].split(" on ")[0] if " using " in line else ""
                kinds.append(f"{kind}{' ' + index if index else ''}")
                break
    execution = None
    for line in plan:
        if line.strip().startswith("Execution Time"):
            execution = float(line.split(":")[1].replace("ms", "").strip())
    return {"scans": list(dict.fromkeys(kinds)), "execution_ms": execution}


def measure(engine, count: int, repeat: int, query_vector: list[float]) -> dict:
    """지금 테이블 상태에서 재는 사용자의 조회 시간을 잰다."""
    today = context.today_in_service_tz()
    request = ContextRequest(user_id=PROBE_USER, character_id=CHARACTER_ID, query=QUERY)
    embedder = InstantEmbedder(query_vector)
    out: dict = {"count": count}

    with Session(engine) as session:
        loaded = context.load_candidates(session, PROBE_USER, CHARACTER_ID, today)
        assert len(loaded) == count, f"넣은 기억 {count}건과 읽은 {len(loaded)}건이 다르다"
        result = context.get_context(session, request, embedder=embedder)
        out["status"], out["facts"] = result.status, len(result.facts)
        assert load_without_vector(session) == count

    out["load"] = timed(engine, lambda s: context.load_candidates(s, PROBE_USER, CHARACTER_ID, today), repeat)
    out["load_no_vector"] = timed(engine, load_without_vector, repeat)
    out["search"] = timed(engine, lambda s: search_similar(s, PROBE_USER, CHARACTER_ID, query_vector, limit=30), repeat)
    out["context"] = timed(engine, lambda s: context.get_context(s, request, embedder=embedder), repeat)

    params = {"user": PROBE_USER, "character": CHARACTER_ID}
    with Session(engine) as session:
        out["load_plan"] = scan_summary(explain(session, LOAD_SQL, params))
        vector_literal = "[" + ",".join(f"{value:.6f}" for value in query_vector) + "]"
        out["search_plan"] = scan_summary(explain(session, SEARCH_SQL, {**params, "q": vector_literal}))
    return out


def table_sizes(engine) -> dict:
    with engine.connect() as connection:
        row = connection.execute(
            text(
                "SELECT (SELECT count(*) FROM ai.memory_versions), pg_total_relation_size('ai.memory_versions'), "
                "pg_total_relation_size('ai.memory_events')"
            )
        ).one()
    return {"version_rows": int(row[0]), "versions_bytes": int(row[1]), "events_bytes": int(row[2])}


def _ms(stat: dict) -> str:
    return f"{stat['p50']:.1f} ({stat['p95']:.1f})"


def render(rounds: list[dict], repeat: int) -> str:
    lines = [
        f"## 기억 건수별 조회 시간 ({date.today().isoformat()})", "",
        f"시간은 ms, 중앙값 (p95), 각 {repeat}회. 임베딩 호출 시간은 빠져 있다(0초짜리 가짜).",
    ]
    for round_ in rounds:
        size = round_["sizes_before"]
        lines += [
            "", f"### 다른 사용자의 기억 {round_['background']:,}건이 깔려 있을 때", "",
            f"측정 시작 때 기억 테이블: 버전 {size['version_rows']:,}행, "
            f"{(size['versions_bytes'] + size['events_bytes']) / 1e6:,.0f}MB(색인 포함)", "",
            "| 이 사용자의 기억 | 전부 읽기 | 벡터 열 빼고 읽기 | 거리 계산 | 조회 전체 | 돌려준 기억 | DB 안 실행 시간 (읽기 / 거리) | 읽는 방식 (읽기) |",
            "| ---: | ---: | ---: | ---: | ---: | ---: | ---: | --- |",
        ]
        for level in round_["levels"]:
            load_plan, search_plan = level["load_plan"], level["search_plan"]
            lines.append(
                f"| {level['count']:,} | {_ms(level['load'])} | {_ms(level['load_no_vector'])} | {_ms(level['search'])} | "
                f"{_ms(level['context'])} | {level['facts']} | {load_plan['execution_ms']:.1f} / {search_plan['execution_ms']:.1f} | "
                f"{'; '.join(load_plan['scans'])} |"
            )
    return "\n".join(lines)


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("--counts", default="10,30,100,300,1000,3000,10000", help="재는 사용자의 기억 건수 단계. 쉼표, 오름차순")
    parser.add_argument("--background", default="0,100000", help="다른 사용자의 기억 건수 단계. 쉼표, 오름차순")
    parser.add_argument("--repeat", type=int, default=30, help="구간별 반복 횟수")
    parser.add_argument("--seed", type=int, default=384, help="질문 벡터를 만드는 난수 씨앗")
    parser.add_argument("--keep", action="store_true", help="끝난 뒤 가짜 기억을 지우지 않는다")
    parser.add_argument("--cleanup-only", action="store_true", help="가짜 기억만 지우고 끝낸다")
    args = parser.parse_args()

    try:
        counts = parse_levels(args.counts, WINDOW_SCHEDULES + 1)
        backgrounds = parse_levels(args.background, 0)
    except ValueError as exc:
        parser.error(str(exc))
    if args.repeat < 3:
        parser.error("--repeat는 3 이상이어야 한다.")

    get_settings.cache_clear()
    settings = get_settings()
    if not settings.database_url or not is_local_database(settings.database_url):
        print("로컬 DB가 아니어서 실행하지 않는다(가짜 행을 넣고 지운다).", file=sys.stderr)
        return 2
    engine = create_engine(settings.database_url)
    remove_rows(engine)  # 이전 실행이 남긴 가짜 행부터 지운다
    if args.cleanup_only:
        print("가짜 기억을 지웠다.")
        return 0

    query_vector = random_vector(args.seed)
    rounds: list[dict] = []
    background_now = 0
    try:
        for background in backgrounds:
            if background > background_now:
                print(f"[배경 {background:,}건] 넣는 중", flush=True)
                add_rows(engine, BACKGROUND_USER_BASE, BACKGROUND_PER_USER, background_now, background, schedules=0)
                background_now = background
            remove_rows(engine, PROBE_USER, PROBE_USER)
            round_ = {"background": background, "sizes_before": table_sizes(engine), "levels": []}
            inserted = 0
            for count in counts:
                add_rows(engine, PROBE_USER, 10**12, inserted, count, schedules=WINDOW_SCHEDULES)
                inserted = count
                vacuum_analyze(engine)
                print(f"[배경 {background:,}건 · 이 사용자 {count:,}건] 재는 중", flush=True)
                round_["levels"].append(measure(engine, count, args.repeat, query_vector))
            rounds.append(round_)
    finally:
        if not args.keep:
            remove_rows(engine)

    report = render(rounds, args.repeat)
    RESULTS_DIR.mkdir(exist_ok=True)
    out = RESULTS_DIR / f"memory-count-latency-{date.today().isoformat()}.json"
    out.write_text(json.dumps({"args": vars(args), "rounds": rounds}, ensure_ascii=False, indent=1), encoding="utf-8")
    print()
    print(report)
    print(f"\n원본: {out}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
