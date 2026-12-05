"""임베딩 거리 분포 측정 (S15P31C109-82). 담당: 윤성용

무엇을 재나
- eval/embedding_pairs.yaml의 기억 문장(facts)과 질문(queries)을 전부 임베딩하고, 모든 (질문, 기억) 쌍의 코사인 거리를 구한다.
- related로 표시한 쌍(관련)과 나머지(무관)의 거리 분포를 비교해, "어느 거리부터 무관"인지(하한) 후보를 낸다.
- 질문별 상위 3개도 찍어 "관련 기억이 1등인가"를 눈으로 확인한다.

비용·재현
- GMS 호출은 2번(기억 묶음 1번, 질문 묶음 1번). 벡터는 eval/results/*.json에 저장해 다시 호출하지 않고 재분석할 수 있다(--from-json).
- --fake 는 GMS 없이 가짜 임베딩(글자 2개씩 세기)으로 스크립트 동작만 확인한다. 숫자에 의미는 없다.

실행 (ai-service 폴더에서, .env에 GMS_API_KEY 필요)
    python eval/embedding_distance.py                 # GMS 호출 + 보고서 저장
    python eval/embedding_distance.py --fake          # 호출 없이 동작 확인
    python eval/embedding_distance.py --from-json eval/results/embedding-distance-2026-10-30.json

하한을 고르는 기준 (면접 3번 축: 평가)
- 관련 쌍은 가능한 한 잡고(재현율), 무관 쌍은 10칸을 채우지 않게 거른다. 둘은 상충하므로 몇 개 후보를 표로 보여 주고 사람이 고른다.
- time_window 태그 쌍은 의미 검색이 놓쳐도 된다(시간 창 갈래가 맡는다). 재현율 계산에서 따로 표시한다.
- 문장 36개짜리 개발용 측정이라 "동작 사례"지 통과율이 아니다. 실제 대화 데이터가 쌓이면 다시 잰다.
"""

from __future__ import annotations

import argparse
import json
import math
import re
import statistics
import sys
import zlib
from datetime import date
from pathlib import Path

import yaml

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT))

from app.memory.models import EMBEDDING_DIMENSIONS  # noqa: E402

PAIRS_PATH = ROOT / "eval" / "embedding_pairs.yaml"
RESULTS_DIR = ROOT / "eval" / "results"
THRESHOLDS = [0.50, 0.55, 0.60, 0.65, 0.70, 0.75, 0.80, 0.85]


class FakeEmbedder:
    """tests/test_memory_embedding.py의 가짜와 같은 방식. 동작 확인용."""

    model = "fake-bigram"

    def embed(self, texts: list[str]) -> list[list[float]]:
        out = []
        for text in texts:
            vector = [0.0] * EMBEDDING_DIMENSIONS
            normalized = re.sub(r"\s+", " ", text.strip())
            for i in range(len(normalized) - 1):
                vector[zlib.crc32(normalized[i : i + 2].encode("utf-8")) % EMBEDDING_DIMENSIONS] += 1.0
            norm = math.sqrt(sum(x * x for x in vector)) or 1.0
            out.append([x / norm for x in vector])
        return out


def cosine_distance(a: list[float], b: list[float]) -> float:
    dot = sum(x * y for x, y in zip(a, b))
    na = math.sqrt(sum(x * x for x in a))
    nb = math.sqrt(sum(y * y for y in b))
    return 1.0 - dot / (na * nb)


def load_pairs() -> dict:
    with PAIRS_PATH.open(encoding="utf-8") as f:
        return yaml.safe_load(f)


def embed_all(pairs: dict, fake: bool) -> dict:
    if fake:
        embedder = FakeEmbedder()
    else:
        from app.memory.embedding import get_embedder

        embedder = get_embedder()
        if embedder is None:
            raise SystemExit("GMS_API_KEY가 없습니다. .env를 확인하거나 --fake로 실행하세요.")
    fact_vectors = embedder.embed([f["text"] for f in pairs["facts"]])
    query_vectors = embedder.embed([q["text"] for q in pairs["queries"]])
    return {
        "model": embedder.model,
        "measured_on": date.today().isoformat(),
        "facts": {f["id"]: v for f, v in zip(pairs["facts"], fact_vectors)},
        "queries": {q["id"]: v for q, v in zip(pairs["queries"], query_vectors)},
    }


def percentile(values: list[float], p: float) -> float:
    if not values:
        return float("nan")
    ordered = sorted(values)
    k = (len(ordered) - 1) * p
    lo, hi = math.floor(k), math.ceil(k)
    return ordered[lo] if lo == hi else ordered[lo] + (ordered[hi] - ordered[lo]) * (k - lo)


def summarize(values: list[float]) -> str:
    if not values:
        return "n=0"
    return (
        f"n={len(values)} | 최소 {min(values):.3f} | 25% {percentile(values, 0.25):.3f} | "
        f"중앙 {statistics.median(values):.3f} | 75% {percentile(values, 0.75):.3f} | 최대 {max(values):.3f}"
    )


def analyze(pairs: dict, vectors: dict) -> str:
    facts = {f["id"]: f for f in pairs["facts"]}
    lines: list[str] = []
    lines.append(f"# 임베딩 거리 분포 ({vectors['measured_on']}, 모델 {vectors['model']})")
    lines.append("")
    lines.append(f"기억 {len(facts)}개 × 질문 {len(pairs['queries'])}개. 거리는 코사인 거리(0 같은 뜻 ~ 2 반대).")
    lines.append("")

    related: list[float] = []
    related_tw: list[float] = []  # time_window 태그 (의미 검색이 놓쳐도 되는 쌍)
    unrelated: list[float] = []
    rows: list[tuple[str, str, float, str]] = []
    per_query: list[str] = []

    for q in pairs["queries"]:
        qv = vectors["queries"][q["id"]]
        tag = q.get("tag", "")
        scored = sorted(
            ((cosine_distance(qv, vectors["facts"][fid]), fid) for fid in facts), key=lambda t: t[0]
        )
        for dist, fid in scored:
            is_related = fid in q["related"]
            if is_related and tag == "time_window":
                related_tw.append(dist)
            elif is_related:
                related.append(dist)
            else:
                unrelated.append(dist)
            rows.append((q["id"], fid, dist, "관련" if is_related else "무관"))
        top = ", ".join(
            f"{fid}({dist:.3f}){'★' if fid in q['related'] else ''}" for dist, fid in scored[:3]
        )
        first_related_rank = next((i + 1 for i, (_, fid) in enumerate(scored) if fid in q["related"]), None)
        rank_text = "관련 없음" if not q["related"] else f"관련 1등 순위 {first_related_rank}"
        per_query.append(f"| {q['id']} | {q['text']} | {top} | {rank_text}{(' · ' + tag) if tag else ''} |")

    lines.append("## 1. 분포")
    lines.append("")
    lines.append(f"- 관련 쌍: {summarize(related)}")
    lines.append(f"- 관련이지만 시간 창 몫(time_window): {summarize(related_tw)}")
    lines.append(f"- 무관 쌍: {summarize(unrelated)}")
    if related and unrelated:
        overlap = sum(1 for d in unrelated if d <= max(related))
        lines.append(
            f"- 겹침: 관련 최대 {max(related):.3f} 아래에 무관 {overlap}개({overlap / len(unrelated):.1%}). "
            f"무관 최소 {min(unrelated):.3f} 위에 관련 {sum(1 for d in related if d >= min(unrelated))}개."
        )
    lines.append("")

    lines.append("## 2. 하한 후보별 효과")
    lines.append("")
    lines.append("하한보다 가까운(작은) 쌍만 후보로 남긴다고 했을 때.")
    lines.append("")
    lines.append("| 하한 | 관련 유지(재현율) | 무관 통과(오탐률) | time_window 유지 |")
    lines.append("| --- | --- | --- | --- |")
    for t in THRESHOLDS:
        keep_r = sum(1 for d in related if d < t)
        pass_u = sum(1 for d in unrelated if d < t)
        keep_tw = sum(1 for d in related_tw if d < t)
        lines.append(
            f"| {t:.2f} | {keep_r}/{len(related)} ({keep_r / len(related):.0%}) | "
            f"{pass_u}/{len(unrelated)} ({pass_u / len(unrelated):.1%}) | {keep_tw}/{len(related_tw)} |"
        )
    lines.append("")

    lines.append("## 3. 질문별 상위 3개 (★ = related로 표시한 기억)")
    lines.append("")
    lines.append("| 질문 | 문장 | 상위 3 (거리) | 비고 |")
    lines.append("| --- | --- | --- | --- |")
    lines.extend(per_query)
    lines.append("")

    lines.append("## 4. 전체 쌍 (거리순)")
    lines.append("")
    lines.append("| 질문 | 기억 | 거리 | 표시 |")
    lines.append("| --- | --- | --- | --- |")
    for qid, fid, dist, label in sorted(rows, key=lambda r: r[2]):
        lines.append(f"| {qid} | {fid} | {dist:.3f} | {label} |")
    lines.append("")
    return "\n".join(lines)


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--fake", action="store_true", help="GMS 없이 가짜 임베딩으로 동작만 확인")
    parser.add_argument("--from-json", type=Path, help="저장된 벡터 파일로 재분석 (호출 없음)")
    args = parser.parse_args()

    pairs = load_pairs()
    if args.from_json:
        vectors = json.loads(args.from_json.read_text(encoding="utf-8"))
    else:
        vectors = embed_all(pairs, fake=args.fake)

    report = analyze(pairs, vectors)
    print(report)

    if args.fake:
        return  # 가짜 숫자는 저장하지 않는다
    RESULTS_DIR.mkdir(exist_ok=True)
    stem = f"embedding-distance-{vectors['measured_on']}"
    if not args.from_json:
        (RESULTS_DIR / f"{stem}.json").write_text(json.dumps(vectors), encoding="utf-8")
    (RESULTS_DIR / f"{stem}.md").write_text(report + "\n", encoding="utf-8")
    print(f"\n저장: {RESULTS_DIR / stem}.md (+ .json)", file=sys.stderr)


if __name__ == "__main__":
    main()
