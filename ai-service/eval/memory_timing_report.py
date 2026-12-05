"""답변 전 기억 구간 지연 집계 (S15P31C109-238). 담당: 윤성용

무엇을 하나
- `MEMORY_TIMING_FILE`로 남긴 JSONL(app/memory/timing.py)을 읽어 단계(register·context)와 경로(path)별로
  건수·중앙값·p95·관측 최댓값·실패 건수·기준 초과 건수를 표로 낸다.
- 실패한 호출도 분모에 넣는다. 빼고 계산하면 "느려서 실패한" 경우가 사라진다.
- p95는 가장 가까운 순위(nearest-rank)로 구하고 "이 조건에서 관측된 p95"라고 적는다. 어떤 표본 수로도 "항상 30초 안"은 말할 수 없다.
- `--replay`로 재생 결과 JSON(eval/replay_chat.py)을 주면 메시지 ID로 register 기록을 잇고, 같은 사용자×캐릭터에서
  그 뒤 가장 가까운 context 기록을 붙여 "Spring 왕복 중 기억이 차지한 몫"을 턴별로 낸다.
  context 기록에는 메시지 ID가 없어서(ContextRequest에 없음) 이 연결은 추정이다. 결과에 그렇게 표시한다.

실행 (ai-service 폴더)
    python eval/memory_timing_report.py eval/results/memory-timing.jsonl
    python eval/memory_timing_report.py eval/results/memory-timing.jsonl --replay eval/results/replay-DEV-02-2026-11-02.json --out eval/results/memory-timing-2026-11-02.md
"""

from __future__ import annotations

import argparse
import json
import math
import statistics
import sys
from collections import defaultdict
from datetime import datetime
from pathlib import Path
from typing import Any

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT))

from app.memory.timing import read_records  # noqa: E402

DEFAULT_OVER_MS = 30_000  # Spring 읽기 타임아웃. 기억 구간 하나가 이걸 넘으면 답변은 이미 실패다
JOIN_WINDOW_SECONDS = 30.0  # register 뒤 이 시간 안의 context 기록만 같은 턴으로 본다


# ---------------------------------------------------------------------------
# 1. 집계
# ---------------------------------------------------------------------------


def percentile_nearest_rank(values: list[int], p: float) -> int:
    """정렬한 값에서 ceil(p·n)번째. 표본이 작으면 꼬리 몇 개에 좌우되므로 '관측된' 값이라고 적는다."""
    if not values:
        raise ValueError("값이 없다")
    ordered = sorted(values)
    rank = max(1, math.ceil(p * len(ordered)))
    return ordered[rank - 1]


def summarize(records: list[dict[str, Any]], over_ms: int = DEFAULT_OVER_MS) -> list[dict[str, Any]]:
    """(stage, path)별 한 줄. path가 없는 register는 '-'."""
    groups: dict[tuple[str, str], list[dict]] = defaultdict(list)
    for r in records:
        groups[(r.get("stage", "?"), r.get("path") or "-")].append(r)
    rows = []
    for (stage, path), items in sorted(groups.items()):
        ms = [int(r.get("ms", 0)) for r in items]
        rows.append({
            "stage": stage, "path": path, "count": len(items),
            "median_ms": int(statistics.median(ms)),
            "p95_ms": percentile_nearest_rank(ms, 0.95),
            "max_ms": max(ms),
            "failed": sum(1 for r in items if r.get("ok") is False),
            "over": sum(1 for v in ms if v > over_ms),
        })
    return rows


def render_summary(rows: list[dict[str, Any]], over_ms: int) -> str:
    lines = [
        f"| 단계 | 경로 | 건수 | 중앙값 | 관측 p95 | 관측 최댓값 | 실패 | {over_ms / 1000:g}s 초과 |",
        "| --- | --- | --- | --- | --- | --- | --- | --- |",
    ]
    for r in rows:
        lines.append(f"| {r['stage']} | {r['path']} | {r['count']} | {r['median_ms']}ms | {r['p95_ms']}ms | {r['max_ms']}ms | {r['failed']} | {r['over']} |")
    return "\n".join(lines)


# ---------------------------------------------------------------------------
# 2. 재생 결과와 잇기 (추정)
# ---------------------------------------------------------------------------


def _parse_at(value: str | None) -> datetime | None:
    if not value:
        return None
    try:
        return datetime.fromisoformat(value)
    except ValueError:
        return None


def join_with_replay(records: list[dict[str, Any]], replay: dict[str, Any]) -> list[dict[str, Any]]:
    """턴마다: Spring 왕복(ms), register(ms), 그 뒤 같은 범위의 가장 가까운 context(ms), 합과 비율."""
    registers = {int(r["message_id"]): r for r in records if r.get("stage") == "register" and r.get("message_id") is not None}
    contexts = sorted((r for r in records if r.get("stage") == "context" and _parse_at(r.get("at"))), key=lambda r: r["at"])
    used: set[int] = set()
    rows = []
    for turn in replay.get("turns", []):
        spring = turn.get("spring") or {}
        if not spring.get("ok"):
            continue
        message_id = int(spring["user_message_id"])
        row: dict[str, Any] = {"turn": turn["turn"], "ref": turn.get("ref"), "message_id": message_id,
                               "spring_ms": spring.get("elapsed_ms"), "register_ms": None, "context_ms": None, "context_path": None}
        reg = registers.get(message_id)
        if reg is not None:
            row["register_ms"] = reg.get("ms")
            reg_at = _parse_at(reg.get("at"))
            for index, ctx in enumerate(contexts):
                if index in used or ctx.get("user_id") != reg.get("user_id") or ctx.get("character_id") != reg.get("character_id"):
                    continue
                ctx_at = _parse_at(ctx.get("at"))
                if reg_at and ctx_at and 0 <= (ctx_at - reg_at).total_seconds() <= JOIN_WINDOW_SECONDS:
                    used.add(index)
                    row["context_ms"], row["context_path"] = ctx.get("ms"), ctx.get("path")
                    break
        parts = [v for v in (row["register_ms"], row["context_ms"]) if v is not None]
        row["memory_ms"] = sum(parts) if parts else None
        row["memory_share"] = (round(row["memory_ms"] / row["spring_ms"], 3)
                               if row["memory_ms"] is not None and row["spring_ms"] else None)
        rows.append(row)
    return rows


def _ms(value: Any) -> str:
    return "-" if value is None else f"{value}ms"


def render_join(rows: list[dict[str, Any]]) -> str:
    lines = [
        "| 턴 | ref | 메시지 ID | Spring 왕복 | register | context(경로) | 기억 합 | 비율 |",
        "| --- | --- | --- | --- | --- | --- | --- | --- |",
    ]
    for r in rows:
        ctx = f"{_ms(r['context_ms'])}({r['context_path']})" if r["context_ms"] is not None else "-"
        share = f"{r['memory_share']:.0%}" if r["memory_share"] is not None else "-"
        lines.append(f"| {r['turn']} | {r['ref'] or ''} | {r['message_id']} | {_ms(r['spring_ms'])} | "
                     f"{_ms(r['register_ms'])} | {ctx} | {_ms(r['memory_ms'])} | {share} |")
    lines.append("")
    lines.append("context 연결은 같은 사용자×캐릭터에서 register 뒤 30초 안의 가장 가까운 기록을 붙인 추정이다(ContextRequest에 메시지 ID가 없음).")
    return "\n".join(lines)


# ---------------------------------------------------------------------------
# 3. 명령행
# ---------------------------------------------------------------------------


def build_report(records: list[dict[str, Any]], over_ms: int, replay: dict[str, Any] | None, source: str,
                 note: str | None = None) -> str:
    parts = [f"# 답변 전 기억 구간 지연 집계 ({source}, 기록 {len(records)}건)", ""]
    if note:
        parts += [f"**주의: {note}**", ""]
    parts += ["실패 호출도 분모에 포함. p95는 nearest-rank로 구한 **이 조건에서 관측된 값**이며, 어떤 표본 수로도 \"항상 30초 안\"을 보장하지 않는다.", "",
              render_summary(summarize(records, over_ms), over_ms)]
    if replay is not None:
        parts += ["", f"## 재생 결과와 잇기 (시나리오 {replay.get('scenario')}, ai_client={replay.get('ai_client_mode')})", "",
                  render_join(join_with_replay(records, replay))]
    return "\n".join(parts) + "\n"


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__.split("\n")[0])
    parser.add_argument("timing_file", help="MEMORY_TIMING_FILE로 남긴 JSONL")
    parser.add_argument("--replay", default=None, help="eval/replay_chat.py 결과 JSON. 주면 턴별로 잇는다")
    parser.add_argument("--over-ms", type=int, default=DEFAULT_OVER_MS, help="초과 건수 기준(ms). 기본 30000")
    parser.add_argument("--out", default=None, help="markdown 저장 경로. 없으면 화면에만")
    parser.add_argument("--note", default=None, help="보고서 머리에 넣을 주의 문구. 예: 로컬 가짜 임베더 샘플, 측정값 아님")
    args = parser.parse_args()

    path = Path(args.timing_file)
    if not path.exists():
        parser.error(f"기록 파일이 없다: {path}")
    records = read_records(path)
    if not records:
        parser.error(f"기록이 비어 있다: {path}")
    replay = json.loads(Path(args.replay).read_text(encoding="utf-8")) if args.replay else None
    report = build_report(records, args.over_ms, replay, path.name, note=args.note)
    print(report)
    if args.out:
        out = Path(args.out)
        out.parent.mkdir(parents=True, exist_ok=True)
        out.write_text(report, encoding="utf-8")
        print(f"저장: {out}")


if __name__ == "__main__":
    main()
