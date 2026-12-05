"""선제발화 조회 경로(proactive) 지연 측정 (S15P31C109-265). 담당: 윤성용

무엇을 하나
- 선제발화용 조회는 `get_context(query=None)`(시간 창의 예정 일정만, 임베딩 없음)인데, 이를 부르는 HTTP API(-81)가 아직 없다.
  그래서 같은 함수를 로컬 DB에 대고 N번 직접 불러 "함수 수준" 지연을 잰다. HTTP·Spring 왕복은 포함되지 않는다. 결과에 그렇게 적는다.
- 기록은 서비스와 같은 `app.memory.timing.measure`를 거친다(path=proactive). `--timing-file`을 주면 그 JSONL에 덧붙여져
  `eval/memory_timing_report.py`가 다른 경로(shortcut·semantic·fallback)와 같은 표에서 집계한다.
- DB는 읽기만 한다.

실행 (ai-service 폴더, .env의 DATABASE_URL. 기억이 10건 넘게 쌓인 사용자×캐릭터로)
    python eval/proactive_timing.py --user 2 --character 2 --turns 25 --timing-file eval/results/memory-timing.jsonl
"""

from __future__ import annotations

import argparse
import math
import os
import statistics
import sys
import time
from datetime import datetime
from pathlib import Path
from typing import Callable

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT))


def percentile_nearest_rank(values: list[int], p: float) -> int:
    """정렬한 값에서 ceil(p·n)번째 (eval/memory_timing_report.py와 같은 정의)."""
    ordered = sorted(values)
    rank = max(1, math.ceil(p * len(ordered)))
    return ordered[min(rank, len(ordered)) - 1]


def summarize(ms: list[int], facts: list[int], statuses: list[str]) -> dict:
    """건수·중앙값·p95·최대·기억 건수 범위·status 분포. 표본이 작으면 p95는 '관측된' 값이다."""
    if not ms:
        raise ValueError("측정값이 없다")
    return {
        "count": len(ms), "median_ms": int(statistics.median(ms)), "p95_ms": percentile_nearest_rank(ms, 0.95),
        "max_ms": max(ms), "facts_min": min(facts), "facts_max": max(facts),
        "statuses": {s: statuses.count(s) for s in sorted(set(statuses))},
    }


def measure_many(call: Callable[[], tuple[str, int]], turns: int, clock: Callable[[], float] = time.perf_counter) -> dict:
    """call()을 turns번 부르고 (status, facts 수)와 걸린 ms를 모은다. 첫 호출은 연결 준비가 섞이므로 따로 적는다."""
    ms: list[int] = []
    facts: list[int] = []
    statuses: list[str] = []
    for _ in range(turns):
        started = clock()
        status, count = call()
        ms.append(round((clock() - started) * 1000))  # int()는 0.02초가 19ms로 깎이는 부동소수 오차가 있다
        statuses.append(status)
        facts.append(count)
    summary = summarize(ms, facts, statuses)
    summary["first_ms"] = ms[0]
    summary["without_first"] = summarize(ms[1:], facts[1:], statuses[1:]) if len(ms) > 1 else None
    return summary


def render(summary: dict, user_id: int, character_id: int) -> str:
    rest = summary["without_first"]
    lines = [
        f"proactive 조회 (user {user_id} × character {character_id}) — 함수 수준, HTTP·Spring 왕복 미포함",
        "| 구간 | 건수 | 중앙값 | p95(관측) | 최대 | 기억 건수 | status |",
        "| --- | --- | --- | --- | --- | --- | --- |",
        f"| 전체 | {summary['count']} | {summary['median_ms']}ms | {summary['p95_ms']}ms | {summary['max_ms']}ms | "
        f"{summary['facts_min']}~{summary['facts_max']} | {summary['statuses']} |",
    ]
    if rest:
        lines.append(f"| 첫 호출 제외 | {rest['count']} | {rest['median_ms']}ms | {rest['p95_ms']}ms | {rest['max_ms']}ms | "
                     f"{rest['facts_min']}~{rest['facts_max']} | {rest['statuses']} |")
    lines.append(f"첫 호출 {summary['first_ms']}ms (연결 준비 포함)")
    return "\n".join(lines)


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__.split("\n")[0])
    parser.add_argument("--user", type=int, required=True)
    parser.add_argument("--character", type=int, required=True)
    parser.add_argument("--turns", type=int, default=25)
    parser.add_argument("--timing-file", default=None, help="MEMORY_TIMING_FILE로 쓸 JSONL. 없으면 설정값(.env) 그대로")
    args = parser.parse_args()
    if args.turns < 1:
        parser.error("--turns는 1 이상")
    if args.timing_file:
        os.environ["MEMORY_TIMING_FILE"] = args.timing_file  # get_settings가 캐시되기 전에 넣어야 한다

    from sqlalchemy import create_engine  # noqa: E402  (환경 변수 설정 뒤에 읽는다)
    from sqlalchemy.orm import Session  # noqa: E402

    from app.core.config import get_settings  # noqa: E402
    from app.memory.context import get_context  # noqa: E402
    from app.memory.schemas import ContextRequest  # noqa: E402

    settings = get_settings()
    if not settings.database_url:
        parser.error(".env의 DATABASE_URL이 필요하다")
    engine = create_engine(settings.database_url)
    with Session(engine) as session:
        def call() -> tuple[str, int]:
            session.rollback()
            result = get_context(session, ContextRequest(user_id=args.user, character_id=args.character, query=None),
                                 now=datetime.now(settings.tz), embedder=None)
            return result.status, len(result.facts)

        summary = measure_many(call, args.turns)
    print(render(summary, args.user, args.character))
    if settings.memory_timing_file:
        print(f"기록: {settings.memory_timing_file} (stage=context, path=proactive)")
    else:
        print("MEMORY_TIMING_FILE이 없어 JSONL에는 남기지 않았다 (표준 출력만)")


if __name__ == "__main__":
    main()
