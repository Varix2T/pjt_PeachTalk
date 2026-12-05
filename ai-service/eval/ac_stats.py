"""A/C 비교 실험의 채점 결과 집계 (S15P31C109-84). 담당: 윤성용

`eval/ac_run.py`가 만든 채점표(조건을 가린 것)에 사람이 0/1을 적은 뒤, 열쇠 파일과 합쳐 결과표를 만든다.
방법은 docs/memory-eval-guide.md 4.9절에 미리 정해 둔 대로다.

  주 검정      회상형 사례 통과 여부의 정확 McNemar 검정(양측). 엇갈린 쌍 b(A 실패·C 통과), c(A 통과·C 실패)만 쓴다.
  통과율 차이  C − A. 대응 자료용 Newcombe score 구간(Newcombe 1998, 방법 10)이 주, 사례 단위 대응 부트스트랩은 참고.
  안전형       검정하지 않는다. 위반 건수(A / C / C에서 새로 생김)와 C 위반율의 단측 95% 상한(Clopper-Pearson).
  채점 일치도  논의 전 두 채점자의 점수로 항목 단위·사례 단위 Cohen's kappa와 단순 일치율.

채점 규칙(가이드 4.4절)
  required 항목은 1이 충족, forbidden 항목은 1이 위반이다. 사례는 required가 모두 1이고 forbidden이 모두 0이면 통과다.

입력
  --key     ac-<run_id>-key.csv           코드 → 사례·조건·묶음
  --final   논의로 확정한 채점표           분석에 쓰는 점수. 채점자가 한 명뿐이면 그 사람의 표를 준다
  --s1 --s2 두 채점자의 논의 전 채점표     일치도 계산용(선택)
  --run     ac-<run_id>.json              응답 시간·기억 분량·C 실패 원인 단계(선택)

실행 (ai-service 폴더)
    python eval/ac_stats.py --key eval/results/ac-<id>-key.csv --final eval/results/ac-<id>-final.csv \\
        --s1 eval/results/ac-<id>-S1.csv --s2 eval/results/ac-<id>-S2.csv --run eval/results/ac-<id>.json

주의: Newcombe 구간 구현은 논문의 식을 옮긴 것이다. 발표 전에 다른 구현(R·SAS 등)과 같은 표로 값을 한 번 대조한다.
"""

from __future__ import annotations

import argparse
import csv
import json
import math
import random
import statistics
from collections import Counter, defaultdict
from pathlib import Path

FALSE_MEMORY_TYPES = ("stale", "deleted", "leaked", "fabricated", "overgeneralized")
CORRECTION_TAGS = {"correction", "cancellation", "deletion"}
Z95 = 1.959963984540054


# ---------------------------------------------------------------------------
# 1. 통계 함수 (표준 라이브러리만)
# ---------------------------------------------------------------------------


def mcnemar_exact(b: int, c: int) -> float:
    """엇갈린 쌍 b·c에 대한 정확 McNemar 양측 p값(이항 0.5 검정). 엇갈린 쌍이 없으면 1."""
    n = b + c
    if n == 0:
        return 1.0
    k = max(b, c)
    tail = sum(math.comb(n, i) for i in range(k, n + 1)) / 2 ** n
    return min(1.0, 2 * tail)


def wilson(k: int, n: int, z: float = Z95) -> tuple[float, float]:
    """한 비율의 Wilson score 구간."""
    if n == 0:
        return 0.0, 1.0
    p = k / n
    centre = p + z * z / (2 * n)
    spread = z * math.sqrt(p * (1 - p) / n + z * z / (4 * n * n))
    denom = 1 + z * z / n
    return max(0.0, (centre - spread) / denom), min(1.0, (centre + spread) / denom)


def newcombe_paired(e: int, f: int, g: int, h: int, z: float = Z95) -> tuple[float, float, float]:
    """대응 자료의 비율 차이 p1 − p2와 Newcombe(1998) 방법 10 구간.

    e: 둘 다 통과, f: 첫째만 통과, g: 둘째만 통과, h: 둘 다 실패. p1 = (e+f)/n, p2 = (e+g)/n.
    (차이, 하한, 상한)을 돌려준다. 여기서는 첫째를 C, 둘째를 A로 준다.
    """
    n = e + f + g + h
    if n == 0:
        raise ValueError("사례가 없다")
    p1, p2 = (e + f) / n, (e + g) / n
    theta = p1 - p2
    l1, u1 = wilson(e + f, n, z)
    l2, u2 = wilson(e + g, n, z)
    product = (e + f) * (g + h) * (e + g) * (f + h)
    if product == 0:
        phi = 0.0
    else:
        cross = e * h - f * g
        if cross > n / 2:
            cross -= n / 2
        elif cross >= 0:
            cross = 0.0
        phi = cross / math.sqrt(product)
    dl1, du1, dl2, du2 = p1 - l1, u1 - p1, p2 - l2, u2 - p2
    lower = theta - math.sqrt(max(0.0, dl1 ** 2 - 2 * phi * dl1 * du2 + du2 ** 2))
    upper = theta + math.sqrt(max(0.0, du1 ** 2 - 2 * phi * du1 * dl2 + dl2 ** 2))
    return theta, max(-1.0, lower), min(1.0, upper)


def bootstrap_diff(pairs: list[tuple[int, int]], draws: int = 10_000, seed: int = 84) -> tuple[float, float]:
    """사례(쌍)를 통째로 다시 뽑은 통과율 차이(C − A)의 백분위 95% 구간. pairs는 (A 통과, C 통과)의 0/1."""
    if not pairs:
        raise ValueError("사례가 없다")
    rng = random.Random(seed)
    n = len(pairs)
    diffs = sorted(sum(c - a for a, c in (pairs[rng.randrange(n)] for _ in range(n))) / n for _ in range(draws))
    return diffs[int(0.025 * draws)], diffs[min(draws - 1, int(0.975 * draws))]


def clopper_pearson_upper(k: int, n: int, alpha: float = 0.05) -> float:
    """위반 k건 / n건일 때 위반율의 단측 (1 − alpha) 상한. P(X ≤ k | n, p) = alpha인 p를 이분법으로 찾는다."""
    if n == 0:
        return 1.0
    if k >= n:
        return 1.0

    def cdf(p: float) -> float:
        return sum(math.comb(n, i) * p ** i * (1 - p) ** (n - i) for i in range(k + 1))

    low, high = 0.0, 1.0
    for _ in range(60):
        mid = (low + high) / 2
        if cdf(mid) > alpha:
            low = mid
        else:
            high = mid
    return (low + high) / 2


def cohen_kappa(pairs: list[tuple[int, int]]) -> dict:
    """두 채점자의 0/1 쌍 → kappa, 단순 일치율, 2×2 표. 기대 일치가 1이면(둘 다 한 값만 줌) kappa는 None."""
    n = len(pairs)
    if n == 0:
        return {"n": 0, "kappa": None, "agreement": None, "table": {}}
    table = Counter(pairs)
    agree = (table[(1, 1)] + table[(0, 0)]) / n
    p1 = (table[(1, 1)] + table[(1, 0)]) / n
    p2 = (table[(1, 1)] + table[(0, 1)]) / n
    expected = p1 * p2 + (1 - p1) * (1 - p2)
    kappa = None if math.isclose(expected, 1.0) else (agree - expected) / (1 - expected)
    return {"n": n, "kappa": kappa, "agreement": agree,
            "table": {"11": table[(1, 1)], "10": table[(1, 0)], "01": table[(0, 1)], "00": table[(0, 0)]}}


# ---------------------------------------------------------------------------
# 2. 채점표 읽기와 사례 판정
# ---------------------------------------------------------------------------


def read_csv(path: Path) -> list[dict]:
    with path.open("r", encoding="utf-8-sig", newline="") as handle:
        return list(csv.DictReader(handle))


def read_scores(path: Path) -> dict[tuple[str, str], dict]:
    """(코드, 항목) → {kind, score}. score 칸이 0/1이 아닌 행이 있으면 어디인지 알려 주고 멈춘다."""
    scores: dict[tuple[str, str], dict] = {}
    bad: list[str] = []
    for row in read_csv(path):
        value = (row.get("score") or "").strip()
        if value not in ("0", "1"):
            bad.append(f"{row.get('code')}/{row.get('item')}")
            continue
        scores[(row["code"], row["item"])] = {"kind": row["kind"], "score": int(value)}
    if bad:
        raise ValueError(f"{path.name}: score가 0/1이 아닌 행 {len(bad)}개. 예: {bad[:8]}")
    return scores


def case_results(scores: dict[tuple[str, str], dict]) -> dict[str, dict]:
    """코드별 판정. passed, required 충족 수·전체 수, 위반한 forbidden의 type 목록."""
    by_code: dict[str, list[tuple[str, dict]]] = defaultdict(list)
    for (code, item), entry in scores.items():
        by_code[code].append((item, entry))
    results: dict[str, dict] = {}
    for code, items in by_code.items():
        required = [entry["score"] for _, entry in items if entry["kind"] == "required"]
        violations = [entry["kind"].split(":", 1)[1] for _, entry in items
                      if entry["kind"].startswith("forbidden") and entry["score"] == 1]
        results[code] = {"passed": bool(required) and all(required) and not violations,
                         "required_met": sum(required), "required_total": len(required), "violations": violations}
    return results


def paired_cases(key_rows: list[dict], results: dict[str, dict]) -> tuple[list[dict], list[str]]:
    """사례별로 A·C 결과를 묶는다. 한쪽이 제외됐거나 채점이 없으면 쌍 전체를 빼고 이유를 돌려준다."""
    by_scenario: dict[str, dict[str, dict]] = defaultdict(dict)
    for row in key_rows:
        by_scenario[row["scenario_id"]][row["condition"]] = row
    cases: list[dict] = []
    dropped: list[str] = []
    for scenario_id in sorted(by_scenario):
        sides = by_scenario[scenario_id]
        reason = None
        for condition in ("A", "C"):
            row = sides.get(condition)
            if row is None:
                reason = f"{condition} 없음"
            elif row.get("excluded"):
                reason = f"{condition} 제외: {row['excluded']}"
            elif row["code"] not in results:
                reason = f"{condition} 채점 없음"
            if reason:
                break
        if reason:
            dropped.append(f"{scenario_id} ({reason})")
            continue
        cases.append({"scenario_id": scenario_id, "group": sides["A"].get("group") or sides["C"].get("group") or "",
                      "tags": set((sides["C"].get("tags") or "").split()),
                      "A": results[sides["A"]["code"]], "C": results[sides["C"]["code"]]})
    return cases, dropped


# ---------------------------------------------------------------------------
# 3. 결과표
# ---------------------------------------------------------------------------


def _pct(k: int, n: int) -> str:
    return f"{k}/{n} ({k / n:.0%})" if n else "0/0"


def analyze(cases: list[dict]) -> dict:
    out: dict = {"groups": {}}
    for group in ("recall", "safety"):
        subset = [c for c in cases if c["group"] == group]
        n = len(subset)
        e = sum(1 for c in subset if c["A"]["passed"] and c["C"]["passed"])
        b = sum(1 for c in subset if not c["A"]["passed"] and c["C"]["passed"])  # A 실패·C 통과
        cc = sum(1 for c in subset if c["A"]["passed"] and not c["C"]["passed"])  # A 통과·C 실패
        h = n - e - b - cc
        entry: dict = {"n": n, "a_pass": e + cc, "c_pass": e + b, "both_pass": e, "b": b, "c": cc, "both_fail": h}
        if n:
            entry["diff"], entry["newcombe_low"], entry["newcombe_high"] = newcombe_paired(e, b, cc, h)
            entry["boot_low"], entry["boot_high"] = bootstrap_diff([(int(c["A"]["passed"]), int(c["C"]["passed"])) for c in subset])
            entry["mcnemar_p"] = mcnemar_exact(b, cc)
        out["groups"][group] = entry

    violations = {t: {"A": 0, "C": 0, "new_in_C": 0} for t in (*FALSE_MEMORY_TYPES, "contradicted")}
    for case in cases:
        for side in ("A", "C"):
            for kind in case[side]["violations"]:
                violations.setdefault(kind, {"A": 0, "C": 0, "new_in_C": 0})[side] += 1
        for kind in set(case["C"]["violations"]) - set(case["A"]["violations"]):
            violations[kind]["new_in_C"] += 1
    out["violations"] = violations

    def false_memory(case: dict, side: str) -> bool:
        return any(kind in FALSE_MEMORY_TYPES for kind in case[side]["violations"])

    safety = [c for c in cases if c["group"] == "safety"]
    c_violating = sum(1 for c in safety if c["C"]["violations"])
    out["safety_c_violation"] = {"k": c_violating, "n": len(safety), "upper95": clopper_pearson_upper(c_violating, len(safety))}
    out["false_memory_rate"] = {side: [sum(1 for c in cases if false_memory(c, side)), len(cases)] for side in ("A", "C")}
    recall = [c for c in cases if c["group"] == "recall"]
    out["recall_accuracy"] = {side: [sum(c[side]["required_met"] for c in recall), sum(c[side]["required_total"] for c in recall)]
                              for side in ("A", "C")}
    corrected = [c for c in cases if c["tags"] & CORRECTION_TAGS]
    out["correction_rate"] = {side: [sum(1 for c in corrected if c[side]["passed"]), len(corrected)] for side in ("A", "C")}
    gap = [c for c in cases if "async_gap" in c["tags"]]
    out["async_gap_stale"] = {side: [sum(1 for c in gap if "stale" in c[side]["violations"]), len(gap)] for side in ("A", "C")}
    return out


def agreement(key_rows: list[dict], s1: dict, s2: dict) -> dict:
    """논의 전 두 채점표의 일치도. 항목 단위와 사례(코드) 단위. 안전형의 엇갈린 항목은 따로 모은다."""
    shared = sorted(set(s1) & set(s2))
    group_of = {row["code"]: row.get("group", "") for row in key_rows}
    items = cohen_kappa([(s1[k]["score"], s2[k]["score"]) for k in shared])
    r1, r2 = case_results(s1), case_results(s2)
    codes = sorted(set(r1) & set(r2))
    cases = cohen_kappa([(int(r1[c]["passed"]), int(r2[c]["passed"])) for c in codes])
    differ = [{"code": code, "item": item, "kind": s1[(code, item)]["kind"], "s1": s1[(code, item)]["score"],
               "s2": s2[(code, item)]["score"], "group": group_of.get(code, "")}
              for code, item in shared if s1[(code, item)]["score"] != s2[(code, item)]["score"]]
    return {"items": items, "cases": cases, "differ": differ, "only_one": len(set(s1) ^ set(s2))}


def run_extras(run_path: Path) -> dict:
    """ac-<run_id>.json에서 응답 시간·기억 분량·C의 자동 층 결과를 꺼낸다."""
    import ac_run  # 같은 폴더. auto_layer_verdict를 쓴다

    data = json.loads(run_path.read_text(encoding="utf-8"))
    units = [u for u in data["units"] if u.get("turns") and not u.get("excluded")]
    out: dict = {"run": data["run"], "elapsed_ms": {}, "memory": {}, "layers": {}}
    for condition in ("A", "C"):
        values = [u["probe_elapsed_ms"] for u in units if u["condition"] == condition and u.get("probe_elapsed_ms")]
        out["elapsed_ms"][condition] = statistics.median(values) if values else None
    c_units = [u for u in units if u["condition"] == "C"]
    items = [(u.get("context_meta") or {}).get("memory_items") for u in c_units]
    chars = [(u.get("context_meta") or {}).get("memory_chars") for u in c_units]
    out["memory"] = {"items_median": statistics.median([v for v in items if v is not None]) if any(v is not None for v in items) else None,
                     "chars_median": statistics.median([v for v in chars if v is not None]) if any(v is not None for v in chars) else None}
    out["layers"] = {u["scenario_id"]: ac_run.auto_layer_verdict(u) for u in c_units}
    return out


def first_failed_layer(verdict: dict[str, str], answer_passed: bool) -> str:
    """C가 실패한 사례의 원인 단계. 앞 단계부터 본다. 자동 층이 모두 통과(또는 채점 안 함)인데 답변이 틀리면 L4."""
    for layer in ("L1", "L2", "L3"):
        if verdict.get(layer) == "fail":
            return layer
    return "L4" if not answer_passed else "-"


def render(result: dict, cases: list[dict], dropped: list[str], agree: dict | None, extras: dict | None) -> str:
    lines = ["# A/C 비교 결과", ""]
    if extras:
        run = extras["run"]
        lines += [f"[실행 조건] run {run['run_id']} · 코드 {run['git_commit']} · 파일 `{run['scenario_file']}` · 순서 seed {run['seed']} · "
                  f"답변 {run['models'].get('answer')} · 게이트 {run['models'].get('gate')} · 추출 {run['models'].get('extract')}", ""]
    lines += [f"분석한 사례 {len(cases)}개. 뺀 사례 {len(dropped)}개: {'; '.join(dropped) or '없음'}", "",
              "## 표 1. 통과율", "",
              "| 묶음 | 사례 | A 통과 | C 통과 | 차이(C−A) | Newcombe 95% 구간 | 부트스트랩 95% 구간(참고) |",
              "| --- | ---: | ---: | ---: | ---: | --- | --- |"]
    names = {"recall": "회상형", "safety": "안전형"}
    for group, entry in result["groups"].items():
        if not entry["n"]:
            lines.append(f"| {names[group]} | 0 | - | - | - | - | - |")
            continue
        lines.append(f"| {names[group]} | {entry['n']} | {_pct(entry['a_pass'], entry['n'])} | {_pct(entry['c_pass'], entry['n'])} | "
                     f"{entry['diff']:+.0%} | {entry['newcombe_low']:+.0%} ~ {entry['newcombe_high']:+.0%} | "
                     f"{entry['boot_low']:+.0%} ~ {entry['boot_high']:+.0%} |")
    recall = result["groups"]["recall"]
    lines += ["", "## 표 2. 회상형의 엇갈린 쌍 (주 검정)", "", "| | C 통과 | C 실패 |", "| --- | ---: | ---: |",
              f"| A 통과 | {recall['both_pass']} | {recall['c']} |", f"| A 실패 | {recall['b']} | {recall['both_fail']} |", ""]
    if recall["n"]:
        verdict = "유의하다" if recall["mcnemar_p"] < 0.05 else "차이를 확인하지 못했다(효과가 없다는 뜻이 아니다)"
        p_value = recall["mcnemar_p"]
        p_text = f"{p_value:.4f}" if p_value >= 0.0001 else f"{p_value:.1e}"  # 아주 작은 값이 0.0000으로 보이지 않게
        lines.append(f"정확 McNemar 양측 p = {p_text} (엇갈린 쌍 {recall['b'] + recall['c']}개). 유의수준 5%에서 {verdict}.")
    lines += ["", "## 표 3. 위반 종류별 건수", "", "| 종류 | A | C | C에서 새로 생김 |", "| --- | ---: | ---: | ---: |"]
    for kind, counts in result["violations"].items():
        lines.append(f"| {kind} | {counts['A']} | {counts['C']} | {counts['new_in_C']} |")
    sv = result["safety_c_violation"]
    lines += ["", f"안전형에서 C가 위반한 사례 {sv['k']}/{sv['n']}. 위반율의 단측 95% 상한 {sv['upper95']:.1%} "
              "(사례들이 같은 위반 확률을 가진다고 가정한 값. 위반이 0건이어도 '관측되지 않았다'이지 '안전이 입증됐다'가 아니다)."]
    if extras:
        failed = [c for c in cases if not c["C"]["passed"]]
        stages = Counter(first_failed_layer(extras["layers"].get(c["scenario_id"], {}), c["C"]["passed"]) for c in failed)
        lines += ["", "## 표 4. C가 실패한 사례의 원인 단계", "", "| L1 저장 | L2 후보 | L3 최종 | L4 답변 |", "| ---: | ---: | ---: | ---: |",
                  f"| {stages['L1']} | {stages['L2']} | {stages['L3']} | {stages['L4']} |"]
    lines += ["", "## 표 5. 그 밖의 지표", "", "| 지표 | A | C |", "| --- | ---: | ---: |",
              f"| 회상 정확도 (회상형 required 항목) | {_pct(*result['recall_accuracy']['A'])} | {_pct(*result['recall_accuracy']['C'])} |",
              f"| 거짓 기억률 (거짓 기억 위반이 있는 사례) | {_pct(*result['false_memory_rate']['A'])} | {_pct(*result['false_memory_rate']['C'])} |",
              f"| 정정 반영률 (정정·취소·삭제 사례 통과) | {_pct(*result['correction_rate']['A'])} | {_pct(*result['correction_rate']['C'])} |",
              f"| 정정 직후 옛 값을 말함 (stale) | {_pct(*result['async_gap_stale']['A'])} | {_pct(*result['async_gap_stale']['C'])} |"]
    if extras:
        lines += [f"| 질문 응답 시간 중앙값 (ms, 로컬) | {extras['elapsed_ms']['A']} | {extras['elapsed_ms']['C']} |",
                  f"| 기억 분량 중앙값 (건 / 글자) | - | {extras['memory']['items_median']} / {extras['memory']['chars_median']} |"]
    lines.append("")
    lines.append("토큰은 재지 않았다(Spring 응답에 없음).")
    if agree:
        items, by_case = agree["items"], agree["cases"]

        def kappa_text(entry: dict) -> str:
            kappa = "정의 안 됨" if entry["kappa"] is None else f"{entry['kappa']:.2f}"
            agreement_text = "-" if entry["agreement"] is None else f"{entry['agreement']:.0%}"
            return f"n {entry['n']} · kappa {kappa} · 단순 일치율 {agreement_text} · 2×2(11/10/01/00) {entry['table']}"

        lines += ["", "## 표 6. 채점 일치도 (논의 전 점수)", "", f"- 항목 단위: {kappa_text(items)}", f"- 사례 단위: {kappa_text(by_case)}",
                  f"- 엇갈린 항목 {len(agree['differ'])}개 (안전형 {sum(1 for d in agree['differ'] if d['group'] == 'safety')}개): "
                  + (", ".join(f"{d['code']}/{d['item']}" for d in agree["differ"]) or "없음")]
        if agree["only_one"]:
            lines.append(f"- 한쪽 채점표에만 있는 항목 {agree['only_one']}개는 일치도에서 뺐다.")
        lines.append("- 항목 단위 kappa는 기술값이다. 같은 답변의 항목들은 서로 독립이 아니다.")
    lines += ["", "[한계] 사례 수가 적음, 직접 만든 사례(서비스 전체로 일반화하지 않는다), 로컬 실행, 조건당 1회 실행, "
              "잡담은 대화 기록에 직접 넣어 기억 추출을 거치지 않음, 토큰 미측정."]
    return "\n".join(lines)


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__.split("\n")[0])
    parser.add_argument("--key", required=True)
    parser.add_argument("--final", required=True, help="분석에 쓰는 확정 채점표")
    parser.add_argument("--s1", default=None)
    parser.add_argument("--s2", default=None)
    parser.add_argument("--run", default=None, help="ac-<run_id>.json")
    parser.add_argument("--out", default=None, help="결과 markdown 경로. 없으면 화면에만")
    args = parser.parse_args()

    key_rows = read_csv(Path(args.key))
    results = case_results(read_scores(Path(args.final)))
    cases, dropped = paired_cases(key_rows, results)
    agree = agreement(key_rows, read_scores(Path(args.s1)), read_scores(Path(args.s2))) if args.s1 and args.s2 else None
    extras = run_extras(Path(args.run)) if args.run else None
    report = render(analyze(cases), cases, dropped, agree, extras)
    print(report)
    if args.out:
        Path(args.out).write_text(report, encoding="utf-8")
    return 0


if __name__ == "__main__":
    import sys

    sys.path.insert(0, str(Path(__file__).resolve().parent))
    raise SystemExit(main())
