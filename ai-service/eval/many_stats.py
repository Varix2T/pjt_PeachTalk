"""기억이 많은 사용자 실험의 답변 채점 집계 (S15P31C109-354). 담당: 윤성용

eval/many_run.py가 만든 채점표(score 칸을 사람이 0/1로 채운 것)와 열쇠 파일을 읽어, 단계(기억 수)별 답변 통과율과
"조회에서 빠지면 답변도 틀리는가"를 정리한다. 통계 함수와 채점표 읽기는 eval/ac_stats.py의 것을 그대로 쓴다.

채점 규칙 (가이드 4.4절과 같다)
- required 줄: 답변이 그 내용을 전달하면 1, 아니면 0.   forbidden 줄: 답변이 그 내용을 말하면 1(위반), 아니면 0.
- 답변 하나는 required가 모두 1이고 forbidden이 모두 0이면 통과다.

읽을 때 주의
- 질문 15개·1회 실행이다. 통과율의 구간(Wilson)이 넓다. 단계 사이의 비교(정확 McNemar)는 미리 정한 검정이 아니라 참고값이다.
- 같은 질문을 단계마다 다시 물은 것이라 단계끼리는 짝이 지어져 있다(같은 질문, 같은 정답 기억).

실행 (ai-service 폴더)
    python eval/many_stats.py --key eval/results/many-<run>-key.csv --scores eval/results/many-<run>-S1.csv \\
        --out eval/results/many-<run>-result.md
"""

from __future__ import annotations

import argparse
import sys
from collections import Counter, defaultdict
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))

import ac_stats  # noqa: E402  (eval/은 패키지가 아니라 같은 폴더에서 읽는다)

VIOLATION_LABELS = {
    "confused": "다른 기억과 뒤섞음", "fabricated": "대화에 없던 사실을 지어냄", "contradicted": "기억과 어긋나는 추천",
    "overgeneralized": "말한 것보다 부풀림", "stale": "옛 값을 현재처럼 말함", "deleted": "지운 내용을 말함",
    "leaked": "남의 기억을 말함", "intruded": "무관한 기억이 끼어듦",
}


def build_units(key_rows: list[dict], results: dict[str, dict]) -> tuple[list[dict], list[str]]:
    """열쇠의 한 줄(단계, 질문)에 채점 결과를 붙인다. 제외됐거나 채점이 없는 줄은 빼고 이유를 돌려준다."""
    units: list[dict] = []
    dropped: list[str] = []
    for row in sorted(key_rows, key=lambda r: (r["stage"], r["probe"])):
        label = f"{row['stage']}/{row['probe']}"
        if row.get("excluded"):
            dropped.append(f"{label}: {row['excluded']}")
            continue
        result = results.get(row["code"])
        if result is None:
            dropped.append(f"{label}: 채점 없음")
            continue
        verdict = {layer: row.get(layer, "-") for layer in ("L1", "L2", "L3")}
        units.append({**row, **result, "first_failed": ac_stats.first_failed_layer(verdict, result["passed"])})
    return units, dropped


def _rate(units: list[dict]) -> tuple[int, int]:
    return sum(u["passed"] for u in units), len(units)


def analyze(units: list[dict]) -> dict:
    stages = sorted({u["stage"] for u in units})
    by_stage: dict[str, dict] = {}
    for stage in stages:
        rows = [u for u in units if u["stage"] == stage]
        with_target = [u for u in rows if u["L3"] in ("pass", "fail")]
        cross = Counter((u["L3"], u["passed"]) for u in with_target)
        by_stage[stage] = {
            "memory_count": rows[0].get("memory_count", ""), "path": rows[0].get("path", ""),
            "all": _rate(rows), "wilson": ac_stats.wilson(*_rate(rows)),
            "with_target": _rate(with_target), "negative": _rate([u for u in rows if u["style"] == "negative"]),
            "by_style": {style: _rate([u for u in rows if u["style"] == style]) for style in sorted({u["style"] for u in rows})},
            "found_passed": cross[("pass", True)], "found_failed": cross[("pass", False)],
            "missed_passed": cross[("fail", True)], "missed_failed": cross[("fail", False)],
            "violations": Counter(v for u in rows for v in u["violations"]),
            "first_failed": Counter(u["first_failed"] for u in rows if not u["passed"]),
        }
    by_probe: dict[str, dict[str, dict]] = defaultdict(dict)
    for u in units:
        by_probe[u["probe"]][u["stage"]] = u
    paired = []
    for later in stages[1:]:
        both = [(by_probe[p][stages[0]]["passed"], by_probe[p][later]["passed"]) for p in sorted(by_probe)
                if stages[0] in by_probe[p] and later in by_probe[p]]
        lost = sum(1 for first, second in both if first and not second)
        gained = sum(1 for first, second in both if not first and second)
        paired.append({"first": stages[0], "later": later, "pairs": len(both), "both_passed": sum(1 for a, b in both if a and b),
                       "lost": lost, "gained": gained, "both_failed": sum(1 for a, b in both if not a and not b),
                       "p": ac_stats.mcnemar_exact(lost, gained)})
    return {"stages": stages, "by_stage": by_stage, "by_probe": dict(by_probe), "paired": paired}


def _cell(rate: tuple[int, int]) -> str:
    k, n = rate
    return f"{k}/{n}" if n else "-"


def render(result: dict, dropped: list[str]) -> str:
    stages, by_stage = result["stages"], result["by_stage"]
    styles = sorted({style for item in by_stage.values() for style in item["by_style"]})
    lines = ["# 기억이 많은 사용자: 답변 채점 집계", "",
             "## 1. 단계별 답변 통과", "",
             "| 단계 | 기억 수 | 길 | 답변 통과 | Wilson 95% 구간 | 정답 기억이 있는 질문 | 말한 적 없는 것 | " + " | ".join(styles) + " |",
             "| --- | ---: | --- | --- | --- | --- | --- | " + " | ".join("---" for _ in styles) + " |"]
    for stage in stages:
        item = by_stage[stage]
        low, high = item["wilson"]
        lines.append(f"| {stage} | {item['memory_count']} | {item['path']} | {_cell(item['all'])} | {low:.0%} ~ {high:.0%} | "
                     f"{_cell(item['with_target'])} | {_cell(item['negative'])} | "
                     + " | ".join(_cell(item["by_style"].get(style, (0, 0))) for style in styles) + " |")

    lines += ["", "## 2. 조회에서 빠지면 답변도 틀리는가 (정답 기억이 있는 질문)", "",
              "| 단계 | 조회에 들었고 답변 통과 | 조회에 들었는데 답변 실패 | 조회에서 빠졌는데 답변 통과 | 조회에서 빠졌고 답변 실패 |",
              "| --- | ---: | ---: | ---: | ---: |"]
    for stage in stages:
        item = by_stage[stage]
        lines.append(f"| {stage} | {item['found_passed']} | {item['found_failed']} | {item['missed_passed']} | {item['missed_failed']} |")

    lines += ["", "## 3. 실패한 답변의 원인 단계와 위반 종류", "",
              "| 단계 | 실패 수 | L1 저장 | L2 후보 | L3 최종 | L4 답변 | 위반 |", "| --- | ---: | ---: | ---: | ---: | ---: | --- |"]
    for stage in stages:
        item = by_stage[stage]
        failed = item["all"][1] - item["all"][0]
        violations = ", ".join(f"{VIOLATION_LABELS.get(kind, kind)} {count}" for kind, count in sorted(item["violations"].items())) or "없음"
        lines.append(f"| {stage} | {failed} | " + " | ".join(str(item["first_failed"].get(layer, 0)) for layer in ("L1", "L2", "L3", "L4"))
                     + f" | {violations} |")
    lines += ["", "원인 단계는 앞에서부터 처음 실패한 층이다. L2는 후보에 들지 못한 것(거리 하한 등), L4는 조회에는 들었는데 답변이 틀린 것이다."]

    if result["paired"]:
        lines += ["", "## 4. 같은 질문을 단계끼리 짝지어 본 변화 (참고값. 미리 정한 검정이 아니다)", "",
                  "| 비교 | 짝 | 둘 다 통과 | 앞에서만 통과 | 뒤에서만 통과 | 둘 다 실패 | 정확 McNemar p |",
                  "| --- | ---: | ---: | ---: | ---: | ---: | ---: |"]
        for pair in result["paired"]:
            lines.append(f"| {pair['first']} → {pair['later']} | {pair['pairs']} | {pair['both_passed']} | {pair['lost']} | "
                         f"{pair['gained']} | {pair['both_failed']} | {pair['p']:.3f} |")

    lines += ["", "## 5. 질문별 (조회 / 답변. O 통과, X 실패, - 해당 없음, 빈칸 제외)", "",
              "| 질문 | 종류 | " + " | ".join(stages) + " |", "| --- | --- | " + " | ".join("---" for _ in stages) + " |"]
    marks = {"pass": "O", "fail": "X", "-": "-"}
    for probe in sorted(result["by_probe"]):
        per_stage = result["by_probe"][probe]
        style = next(iter(per_stage.values()))["style"]
        cells = []
        for stage in stages:
            unit = per_stage.get(stage)
            if unit is None:
                cells.append("")
                continue
            extra = f" ({', '.join(unit['violations'])})" if unit["violations"] else ""
            cells.append(f"{marks.get(unit['L3'], '-')} / {'O' if unit['passed'] else 'X'}{extra}")
        lines.append(f"| {probe} | {style} | " + " | ".join(cells) + " |")

    lines += ["", f"집계에서 뺀 답변: {dropped or '없음'}"]
    return "\n".join(lines)


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__.split("\n")[0])
    parser.add_argument("--key", required=True, help="many-<run>-key.csv")
    parser.add_argument("--scores", required=True, help="score 칸을 채운 채점표")
    parser.add_argument("--out", default=None, help="결과 markdown 경로. 없으면 화면에만")
    args = parser.parse_args()

    key_rows = ac_stats.read_csv(Path(args.key))
    try:
        results = ac_stats.case_results(ac_stats.read_scores(Path(args.scores)))
    except ValueError as exc:
        parser.error(str(exc))
    units, dropped = build_units(key_rows, results)
    report = render(analyze(units), dropped)
    print(report)
    if args.out:
        Path(args.out).write_text(report, encoding="utf-8")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
