"""기억 추출 앞 단계(0 규칙, 1 게이트)가 기억할 말을 얼마나 놓치는지 잰다 (S15P31C109-390).

사용자 메시지는 추출 전에 두 단계를 거친다. 0단계 규칙은 감탄·웃음만 있으면 건너뛰고(모델 호출 없음), 1단계 게이트는
작은 모델이 "기억할 말이 있나"에 예/아니오로 답한다. 여기서 "없음"이 되면 그 말은 저장되지 않는다.

  놓침 비율   = 기억할 말이 있는 메시지 중 "없음"으로 걸러진 비율 (작을수록 좋다. 놓치면 되돌릴 수 없다)
  헛통과 비율 = 기억할 말이 없는 메시지 중 통과한 비율 (추출 호출 1번이 낭비될 뿐이라 덜 아프다)

명령 셋

  sheet   운영에서 읽어 온 판정 기록(jsonl, 저장소 밖)을 판정을 가린 정답표로 바꾼다. 순서를 섞는다.
            <out>-sheet.csv  no, previous, message, label, note      ← 채점자가 label(1/0/?)을 채운다
            <out>-key.csv    no, job_id, verdict(rule|gate_no|gate_yes), applied  ← 채점이 끝난 뒤에만 연다
  stats   정답표(1~2명)와 열쇠로 놓침·헛통과 비율, 신뢰구간, 채점자 간 일치도를 계산한다.
  run     사례 세트(eval/scenarios/gate.yaml)를 실제 규칙·게이트에 --repeat번 넣어 종류별 놓침을 본다. **실제 GMS 호출.**

label: 1 = 기억할 말 있음, 0 = 없음, ? = 애매함. 기준은 게이트 지시문과 같다(일정·취향·신상·이어지는 상태·의미를 둔 사연,
또는 이미 기억한 것의 변경·취소·끝남·잊어 달라는 요청. 지금 기분만·감탄·인사는 0).

실행 (ai-service 폴더):

    python eval/gate_miss.py sheet --source <ops.jsonl> --out eval/results/gate-miss-ops-2026-11-13
    python eval/gate_miss.py stats --key ...-key.csv --labels ...-S1.csv --labels2 ...-S2.csv
    python eval/gate_miss.py run --dry-run          # 호출 수만 본다
    python eval/gate_miss.py run --repeat 3         # 실제 호출 (항목 수 × 3, 규칙에서 걸러진 것은 호출 안 함)

운영 원문이 든 파일(csv·jsonl)은 git에 올라가지 않는다(.gitignore의 eval/results/*.csv, *.jsonl).
"""

from __future__ import annotations

import argparse
import asyncio
import csv
import json
import random
import sys
from collections import Counter, defaultdict
from datetime import date, datetime, timezone
from pathlib import Path

import yaml

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT))
sys.path.insert(0, str(ROOT / "eval"))

from ac_stats import clopper_pearson_upper, cohen_kappa, wilson  # noqa: E402

RESULTS_DIR = ROOT / "eval" / "results"
VERDICTS = ("rule", "gate_no", "gate_yes")
LABELS = {"1": 1, "0": 0, "?": None}
POSITIVE_TYPES = ("explicit", "short_reply", "indirect", "mixed", "name")
NEGATIVE_TYPES = ("chat", "mood", "question", "other", "lookalike")
TYPE_NAMES = {
    "explicit": "분명하게 말함", "short_reply": "직전 말에 기대는 짧은 답", "indirect": "돌려 말함", "mixed": "잡담·웃음에 섞임", "name": "불러 달라는 이름·호칭",
    "chat": "인사·맞장구·잡담", "mood": "지금 기분만", "question": "캐릭터에게 묻기", "other": "캐릭터·남의 이야기", "lookalike": "낱말 하나지만 이름 아님",
}


# ---------------------------------------------------------------------------
# sheet: 운영 기록 → 판정을 가린 정답표
# ---------------------------------------------------------------------------


def verdict_of(row: dict) -> str:
    """작업 기록 한 줄의 판정. 규칙에서 건너뜀 / 게이트 아니오 / 게이트 예."""
    if row.get("stage") == "rule":
        return "rule"
    return "gate_yes" if str(row.get("gate_yes")).lower() == "true" else "gate_no"


def build_sheet(rows: list[dict], seed: int) -> tuple[list[dict], list[dict]]:
    """(정답표, 열쇠). 끝난 작업이고 메시지 원문이 있는 것만, 순서를 섞어 번호를 다시 매긴다."""
    usable = [row for row in rows if row.get("status") == "done" and row.get("message")]
    random.Random(seed).shuffle(usable)
    sheet, key = [], []
    for number, row in enumerate(usable, start=1):
        sheet.append({"no": number, "previous": row.get("previous") or "", "message": row["message"], "label": "", "note": ""})
        key.append({"no": number, "job_id": row["job_id"], "verdict": verdict_of(row), "applied": row.get("applied") or 0})
    return sheet, key


def write_csv(path: Path, rows: list[dict]) -> None:
    with path.open("w", encoding="utf-8-sig", newline="") as handle:  # 엑셀에서 한글이 깨지지 않게 BOM을 붙인다
        writer = csv.DictWriter(handle, fieldnames=list(rows[0].keys()))
        writer.writeheader()
        writer.writerows(rows)


def read_csv(path: Path) -> list[dict]:
    with path.open(encoding="utf-8-sig", newline="") as handle:
        return list(csv.DictReader(handle))


# ---------------------------------------------------------------------------
# stats: 정답표 + 열쇠 → 놓침·헛통과 비율
# ---------------------------------------------------------------------------


def read_labels(path: Path) -> dict[int, int | None]:
    """no → 1 / 0 / None(애매). 빈칸이나 다른 값이 있으면 채점이 덜 끝난 것이므로 멈춘다."""
    labels: dict[int, int | None] = {}
    for row in read_csv(path):
        raw = (row.get("label") or "").strip()
        if raw not in LABELS:
            raise ValueError(f"{path.name} no {row.get('no')}: label은 1, 0, ? 중 하나여야 한다 (지금 {raw!r})")
        labels[int(row["no"])] = LABELS[raw]
    return labels


def rate(k: int, n: int) -> dict:
    """비율과 95% 구간(Wilson). 0건이면 위쪽 한계만 정확 계산(Clopper-Pearson 단측 95%)을 같이 준다."""
    low, high = wilson(k, n)
    out = {"k": k, "n": n, "rate": k / n if n else None, "low": low, "high": high}
    if n and k == 0:
        out["upper_exact"] = clopper_pearson_upper(0, n)
    return out


def confusion(labels: dict[int, int | None], verdicts: dict[int, str], ambiguous_as: int | None = None) -> dict:
    """정답(1/0)과 판정(통과/걸러짐)의 2×2. 애매(None)는 ambiguous_as로 바꾸거나, None이면 뺀다."""
    table = Counter()
    by_verdict = Counter()
    for number, label in labels.items():
        if label is None:
            label = ambiguous_as
        if label is None:
            continue
        passed = verdicts[number] == "gate_yes"
        table[(label, passed)] += 1
        if label == 1 and not passed:
            by_verdict[verdicts[number]] += 1
    positives = table[(1, True)] + table[(1, False)]
    negatives = table[(0, True)] + table[(0, False)]
    return {
        "tp": table[(1, True)], "fn": table[(1, False)], "fp": table[(0, True)], "tn": table[(0, False)],
        "miss": rate(table[(1, False)], positives),
        "false_pass": rate(table[(0, True)], negatives),
        "missed_at": {"rule": by_verdict["rule"], "gate": by_verdict["gate_no"]},
    }


def analyze(key_rows: list[dict], first: dict[int, int | None], second: dict[int, int | None] | None) -> dict:
    verdicts = {int(row["no"]): row["verdict"] for row in key_rows}
    missing = sorted(set(verdicts) - set(first))
    if missing:
        raise ValueError(f"정답표에 없는 번호가 있다: {missing[:5]} …")
    out = {
        "n": len(verdicts),
        "verdicts": dict(Counter(verdicts.values())),
        "ambiguous": sum(label is None for label in first.values()),
        "main": confusion(first, verdicts),  # 애매한 것은 뺀다
        "ambiguous_as_memory": confusion(first, verdicts, ambiguous_as=1),
        "ambiguous_as_none": confusion(first, verdicts, ambiguous_as=0),
        "missed": sorted(n for n, label in first.items() if label == 1 and verdicts[n] != "gate_yes"),
    }
    if second is not None:
        pairs = [(first[n], second[n]) for n in verdicts if n in second and first[n] is not None and second[n] is not None]
        out["agreement"] = cohen_kappa(pairs)
        out["agreement"]["either_ambiguous"] = sum(
            1 for n in verdicts if n in second and (first[n] is None or second[n] is None)
        )
        out["disagreed"] = sorted(n for n in verdicts if n in second and first[n] != second[n])
    return out


def _pct(stat: dict) -> str:
    if not stat["n"]:
        return "- (0건)"
    text = f"{stat['k']}/{stat['n']} = {stat['rate'] * 100:.1f}% (95% 구간 {stat['low'] * 100:.1f}~{stat['high'] * 100:.1f}%)"
    if "upper_exact" in stat:
        text += f", 정확 계산 위쪽 한계 {stat['upper_exact'] * 100:.1f}%"
    return text


def render_stats(result: dict) -> str:
    main = result["main"]
    lines = [
        f"## 운영 대화의 규칙·게이트 판정 ({date.today().isoformat()})", "",
        f"- 메시지 {result['n']}건. 판정: 규칙에서 건너뜀 {result['verdicts'].get('rule', 0)} · "
        f"게이트 아니오 {result['verdicts'].get('gate_no', 0)} · 게이트 예 {result['verdicts'].get('gate_yes', 0)}",
        f"- 정답이 애매(?)한 것 {result['ambiguous']}건은 아래 주 결과에서 뺐다.", "",
        "| | 통과(게이트 예) | 걸러짐(규칙·게이트 아니오) |", "| --- | ---: | ---: |",
        f"| 기억할 말 있음 | {main['tp']} | {main['fn']} |",
        f"| 기억할 말 없음 | {main['fp']} | {main['tn']} |", "",
        f"- **놓침 비율**: {_pct(main['miss'])}. 놓친 곳: 규칙 {main['missed_at']['rule']}건 · 게이트 {main['missed_at']['gate']}건",
        f"- **헛통과 비율**: {_pct(main['false_pass'])}",
        f"- 애매한 것을 전부 \"있음\"으로 보면 놓침 {_pct(result['ambiguous_as_memory']['miss'])}",
        f"- 애매한 것을 전부 \"없음\"으로 보면 놓침 {_pct(result['ambiguous_as_none']['miss'])}",
        f"- 놓친 메시지 번호: {result['missed'] or '없음'}",
    ]
    if "agreement" in result:
        a = result["agreement"]
        kappa = "계산 불가" if a["kappa"] is None else f"{a['kappa']:.2f}"
        lines += [
            "", f"- 채점자 간 일치: {a['n']}건 중 단순 일치 {a['agreement'] * 100:.1f}%, kappa {kappa} "
            f"(둘 중 하나라도 애매로 둔 {a['either_ambiguous']}건 제외). 엇갈린 번호: {result['disagreed'] or '없음'}",
        ]
    return "\n".join(lines)


# ---------------------------------------------------------------------------
# run: 사례 세트를 실제 규칙·게이트에 넣는다
# ---------------------------------------------------------------------------


def load_set(path: Path) -> list[dict]:
    doc = yaml.safe_load(path.read_text(encoding="utf-8"))
    items = doc.get("items") or []
    seen = set()
    for item in items:
        if item.get("label") not in (0, 1) or not item.get("text") or not item.get("id"):
            raise ValueError(f"항목 형식이 틀렸다: {item}")
        allowed = POSITIVE_TYPES if item["label"] == 1 else NEGATIVE_TYPES
        if item.get("type") not in allowed:
            raise ValueError(f"{item['id']}: label {item['label']}의 type은 {allowed} 중 하나여야 한다")
        if item["id"] in seen:
            raise ValueError(f"id가 겹친다: {item['id']}")
        seen.add(item["id"])
    return items


async def run_set(items: list[dict], repeat: int, gate_llm, concurrency: int) -> list[dict]:
    """항목마다 규칙을 보고, 통과하면 게이트를 repeat번 부른다. 서비스 코드의 rule_skips·run_gate를 그대로 쓴다."""
    from app.memory.extraction import ExtractionError, rule_skips, run_gate
    from app.memory.schemas import ExtractionInput, RecentMessage, SourceMessage

    limit = asyncio.Semaphore(concurrency)

    async def one_call(given: ExtractionInput) -> dict:
        for attempt in range(3):
            usage: list = []
            try:
                async with limit:
                    verdict = await run_gate(gate_llm, given, usage)
                return {"passed": verdict.has_memory, "raw": verdict.raw, "error": None}
            except ExtractionError as exc:
                error = str(exc)
                await asyncio.sleep(2 * (attempt + 1))
        return {"passed": None, "raw": "", "error": error}

    async def one_item(item: dict) -> dict:
        out = {key: item.get(key) for key in ("id", "label", "type", "text", "previous")}
        if rule_skips(item["text"]):
            # 서비스에서는 보류 중인 기억이 있으면 규칙에 걸려도 게이트로 넘기지만, 여기서는 보류가 없는 일반 경우를 본다
            out["rule_skipped"], out["calls"] = True, []
            return out
        recent = [RecentMessage(role="assistant", text=item["previous"])] if item.get("previous") else []
        given = ExtractionInput(
            user_id=1, character_id=1, recent=recent,
            message=SourceMessage(message_id=1, text=item["text"], at=datetime.now(timezone.utc)),
        )
        out["rule_skipped"] = False
        out["calls"] = await asyncio.gather(*(one_call(given) for _ in range(repeat)))
        return out

    return await asyncio.gather(*(one_item(item) for item in items))


def summarize_run(results: list[dict]) -> dict:
    """종류별: 한 번이라도 걸러진 항목 수, 호출 단위 걸러진 비율, 판정이 흔들린 항목 수."""
    by_type: dict[str, dict] = defaultdict(lambda: {"items": 0, "blocked_items": 0, "always_blocked": 0, "calls": 0, "blocked_calls": 0, "unstable": 0, "errors": 0})
    blocked_cases = []
    for result in results:
        stat = by_type[result["type"]]
        stat["items"] += 1
        if result["rule_skipped"]:
            outcomes = [False]
            where = "규칙"
        else:
            stat["errors"] += sum(call["passed"] is None for call in result["calls"])
            outcomes = [call["passed"] for call in result["calls"] if call["passed"] is not None]
            where = "게이트"
        stat["calls"] += len(outcomes)
        blocked = sum(1 for passed in outcomes if not passed)
        stat["blocked_calls"] += blocked
        if blocked:
            stat["blocked_items"] += 1
            blocked_cases.append({"id": result["id"], "label": result["label"], "type": result["type"], "where": where,
                                  "blocked": blocked, "of": len(outcomes), "text": result["text"], "previous": result.get("previous")})
        if outcomes and blocked == len(outcomes):
            stat["always_blocked"] += 1
        if 0 < blocked < len(outcomes):
            stat["unstable"] += 1
    return {"by_type": dict(by_type), "blocked_cases": blocked_cases}


def render_run(summary: dict, repeat: int, model: str | None) -> str:
    by_type = summary["by_type"]

    def total(types: tuple[str, ...], field: str) -> int:
        return sum(by_type[t][field] for t in types if t in by_type)

    lines = [
        f"## 사례 세트의 규칙·게이트 판정 ({date.today().isoformat()})", "",
        f"게이트 모델 `{model}`, 항목마다 {repeat}번. 규칙에서 걸러진 항목은 게이트를 부르지 않는다.", "",
        "### 기억할 말이 있는 메시지 (걸러지면 놓침)", "",
        "| 종류 | 항목 | 한 번이라도 놓친 항목 | 매번 놓친 항목 | 판정이 흔들린 항목 | 호출 단위 놓침 |",
        "| --- | ---: | ---: | ---: | ---: | ---: |",
    ]
    for name in POSITIVE_TYPES:
        if name in by_type:
            s = by_type[name]
            lines.append(f"| {TYPE_NAMES[name]} | {s['items']} | {s['blocked_items']} | {s['always_blocked']} | {s['unstable']} | {s['blocked_calls']}/{s['calls']} |")
    k, n = total(POSITIVE_TYPES, "blocked_calls"), total(POSITIVE_TYPES, "calls")
    lines += [f"| **합계** | {total(POSITIVE_TYPES, 'items')} | {total(POSITIVE_TYPES, 'blocked_items')} | {total(POSITIVE_TYPES, 'always_blocked')} | "
              f"{total(POSITIVE_TYPES, 'unstable')} | {k}/{n} |", "",
              "### 기억할 말이 없는 메시지 (통과하면 헛통과)", "",
              "| 종류 | 항목 | 한 번이라도 통과한 항목 | 호출 단위 통과 |", "| --- | ---: | ---: | ---: |"]
    for name in NEGATIVE_TYPES:
        if name in by_type:
            s = by_type[name]
            passed_items = s["items"] - s["always_blocked"]
            lines.append(f"| {TYPE_NAMES[name]} | {s['items']} | {passed_items} | {s['calls'] - s['blocked_calls']}/{s['calls']} |")
    errors = sum(s["errors"] for s in by_type.values())
    lines += ["", f"호출 실패(재시도 뒤에도) {errors}건.", "", "### 놓친 사례", "", "| id | 종류 | 걸러진 곳 | 횟수 | 직전 캐릭터 말 | 메시지 |", "| --- | --- | --- | ---: | --- | --- |"]
    for case in summary["blocked_cases"]:
        if case["label"] == 1:
            lines.append(f"| {case['id']} | {TYPE_NAMES[case['type']]} | {case['where']} | {case['blocked']}/{case['of']} | {case['previous'] or ''} | {case['text']} |")
    return "\n".join(lines)


# ---------------------------------------------------------------------------
# 명령
# ---------------------------------------------------------------------------


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    commands = parser.add_subparsers(dest="command", required=True)

    sheet = commands.add_parser("sheet", help="운영 판정 기록을 판정을 가린 정답표로 바꾼다")
    sheet.add_argument("--source", type=Path, required=True, help="한 줄에 JSON 하나인 판정 기록(저장소 밖에 둔다)")
    sheet.add_argument("--out", type=Path, required=True, help="출력 파일 앞부분. -sheet.csv, -key.csv가 붙는다")
    sheet.add_argument("--seed", type=int, default=390)

    stats = commands.add_parser("stats", help="정답표와 열쇠로 놓침·헛통과 비율을 계산한다")
    stats.add_argument("--key", type=Path, required=True)
    stats.add_argument("--labels", type=Path, required=True, help="채점자 1의 정답표(주 분석)")
    stats.add_argument("--labels2", type=Path, default=None, help="채점자 2의 정답표(일치도용)")

    run = commands.add_parser("run", help="사례 세트를 실제 규칙·게이트에 넣는다 (실제 GMS 호출)")
    run.add_argument("--file", type=Path, default=ROOT / "eval" / "scenarios" / "gate.yaml")
    run.add_argument("--repeat", type=int, default=3)
    run.add_argument("--concurrency", type=int, default=2, help="동시에 보내는 호출 수(4개에서 거절이 있었다, -371)")
    run.add_argument("--only-type", default=None, help="이 종류의 항목만 돌린다(예: name). 결과 파일 이름에 종류가 붙는다")
    run.add_argument("--tag", default=None, help="결과 파일 이름 끝에 붙일 말(예: before, after)")
    run.add_argument("--dry-run", action="store_true", help="호출하지 않고 항목 수·예상 호출 수만 본다")

    args = parser.parse_args()

    if args.command == "sheet":
        rows = [json.loads(line) for line in args.source.read_text(encoding="utf-8").splitlines() if line.startswith("{")]
        sheet_rows, key_rows = build_sheet(rows, args.seed)
        args.out.parent.mkdir(parents=True, exist_ok=True)
        write_csv(Path(f"{args.out}-sheet.csv"), sheet_rows)
        write_csv(Path(f"{args.out}-key.csv"), key_rows)
        print(f"정답표 {len(sheet_rows)}건: {args.out}-sheet.csv (열쇠 {args.out}-key.csv는 채점이 끝난 뒤에만 연다)")
        return 0

    if args.command == "stats":
        second = read_labels(args.labels2) if args.labels2 else None
        print(render_stats(analyze(read_csv(args.key), read_labels(args.labels), second)))
        return 0

    items = load_set(args.file)
    if args.only_type:
        items = [item for item in items if item["type"] == args.only_type]
        if not items:
            parser.error(f"종류 {args.only_type!r}인 항목이 없다")
    from app.memory.extraction import rule_skips

    to_gate = sum(1 for item in items if not rule_skips(item["text"]))
    print(f"항목 {len(items)}개(기억할 말 {sum(i['label'] for i in items)} · 없음 {sum(1 - i['label'] for i in items)}), "
          f"규칙에서 걸러짐 {len(items) - to_gate}개, 게이트 호출 예정 {to_gate * args.repeat}회", flush=True)
    if args.dry_run:
        return 0
    from app.memory.llm import get_gate_llm

    gate_llm = get_gate_llm()
    results = asyncio.run(run_set(items, args.repeat, gate_llm, args.concurrency))
    summary = summarize_run(results)
    RESULTS_DIR.mkdir(exist_ok=True)
    suffix = "".join(f"-{part}" for part in (args.only_type, args.tag) if part)
    out = RESULTS_DIR / f"gate-miss-set-{date.today().isoformat()}{suffix}.json"
    out.write_text(json.dumps({"repeat": args.repeat, "model": gate_llm.model, "results": results, "summary": summary}, ensure_ascii=False, indent=1), encoding="utf-8")
    print()
    print(render_run(summary, args.repeat, gate_llm.model))
    print(f"\n원본: {out}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
