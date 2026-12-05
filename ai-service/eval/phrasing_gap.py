"""질문과 저장문의 표현 차이를 줄이는 방법 비교 (S15P31C109-371). 담당: 윤성용

무엇을 하나
- eval/many_run.py가 남긴 기록(기억 문장 전부 + 질문 + 정답 기억)을 읽어, 방법마다 질문과 기억을 **다시 임베딩**하고
  정답 기억의 거리·순위와 조회 결과가 어떻게 달라지는지 계산한다. 채팅은 보내지 않는다(답변 생성 0회).
- 비교하는 방법 (전략 문서 §6.1의 대응 후보)
    base        지금 그대로: 질문 원문 ↔ 저장문, text-embedding-3-small
    rewrite     (가) 질문을 저장문과 같은 서술문으로 바꿔 임베딩한다. 채팅마다 LLM 1회가 더 든다
    augment     (나) 저장문 뒤에 넓은 말을 괄호로 붙여 임베딩한다. 저장할 때 한 번이고 채팅 지연은 없다
    both        (가)+(나)
    large       (다) text-embedding-3-large, 원래 차원(3,072)
    large-1536  (다) 같은 모델을 1,536차원으로 줄여 받은 것. 지금 DB 열(vector(1536))에 그대로 들어가는 형태
- 조회 결과는 서비스와 같은 규칙으로 계산한다(many_run.simulate: 하한 0.70 + 가장 가까운 3건 보장, 예산 10건·1,500자).
  큰 모델은 거리의 눈금이 달라 하한 0.70이 맞지 않을 수 있으므로, 눈금과 무관한 순위(1위·3위·10위 안)를 같이 적는다.

읽을 때 주의
- (나)는 이미 저장된 문장에 넓은 말을 **나중에 붙여** 흉내 낸 것이다. 실제로는 추출 프롬프트를 바꿔야 하고, 그때 모델이 붙이는 말은 다를 수 있다.
- (가)에서 모델이 "사용자에 대한 사실이 필요 없다"고 답하면(`없음`) 질문 원문으로 검색한다. 몇 개가 그랬는지 따로 센다.
- LLM 출력은 실행마다 조금씩 다르다. 결과와 함께 바꾼 문장 전부를 기록에 남긴다. 임베딩과 LLM 출력은 캐시 파일에 저장해 다시 돌릴 때 호출하지 않는다.

실행 (ai-service 폴더. GMS_API_KEY 필요. 채팅 서버·DB는 필요 없다)
    python eval/phrasing_gap.py --dry-run                 # 호출 수만 센다
    python eval/phrasing_gap.py                           # 두 기록 모두
    python eval/phrasing_gap.py --record many-2026-11-12  # 한 기록만
"""

from __future__ import annotations

import argparse
import asyncio
import hashlib
import json
import math
import statistics
import sys
import time
from datetime import date, datetime, timezone
from pathlib import Path
from typing import Any, Awaitable, Callable

import httpx

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT))
sys.path.insert(0, str(Path(__file__).resolve().parent))

import many_run  # noqa: E402  (eval/은 패키지가 아니라 같은 폴더에서 읽는다)
from app.core.config import get_settings  # noqa: E402
from app.memory.embedding import DEFAULT_GMS_BASE_URL  # noqa: E402

RESULTS_DIR = ROOT / "eval" / "results"
DEFAULT_RECORDS = ["many-2026-11-12", "many-floor-2026-11-12"]
SMALL, LARGE = "text-embedding-3-small", "text-embedding-3-large"
NOTHING = "없음"
FLOOR, GUARANTEE, MAX_ITEMS, MAX_CHARS = 0.70, 3, 10, 1500
BACKOFF_SECONDS = 3.0  # LLM 호출이 실패했을 때 다시 부르기 전에 쉬는 시간(시도마다 늘린다)

# 방법 → (질문 문장 종류, 기억 문장 종류, 임베딩 모델, 차원 지정)
VARIANTS: dict[str, tuple[str, str, str, int | None]] = {
    "base": ("question", "memory", SMALL, None),
    "rewrite": ("rewritten", "memory", SMALL, None),
    "augment": ("question", "augmented", SMALL, None),
    "both": ("rewritten", "augmented", SMALL, None),
    "large": ("question", "memory", LARGE, None),
    "large-1536": ("question", "memory", LARGE, 1536),
}
VARIANT_LABELS = {
    "base": "지금 그대로", "rewrite": "(가) 질문을 서술문으로", "augment": "(나) 저장문에 넓은 말", "both": "(가)+(나)",
    "large": "(다) 큰 임베딩 모델 3,072차원", "large-1536": "(다) 큰 임베딩 모델 1,536차원",
}

# 예시는 평가 세트(many.yaml·floor.yaml·final.yaml)에 없는 소재로만 썼다.
REWRITE_SYSTEM = """너는 기억 검색어를 만드는 도구다. 사용자가 AI 캐릭터에게 한 말을 받는다.
그 말에 잘 답하려면 캐릭터가 사용자에 대해 알고 있어야 할 사실이 무엇인지, 한국어 서술문 한 문장으로 적어라.

규칙
- 기억 저장문과 같은 말투로 적는다: "사용자는 ~함", "사용자의 ~", "사용자가 ~하는 ~".
- 답을 지어내지 않는다. 모르는 부분은 넓은 말로 적는다(이름, 날짜, 종류, 취향, 못 먹는 음식 같은 말).
- 사용자의 말에 나온 구체적인 낱말(음식, 장소, 활동)은 남기고, 그것과 이어질 만한 사용자의 사정(건강, 취향, 사는 곳, 일정)을 함께 적는다.
- 사용자에 대한 사실이 없어도 답할 수 있는 말(인사, 맞장구, 캐릭터 자신에 대한 질문)이면 "없음"이라고만 적는다.
- 설명·따옴표 없이 문장 하나만 출력한다.

예시
사용자의 말: 내 생일이 언제라고 했지?
출력: 사용자의 생일 날짜
사용자의 말: 오늘 저녁에 마라탕 먹으러 갈까?
출력: 사용자가 마라탕을 먹으려 함. 사용자의 음식 취향, 못 먹는 음식, 건강 사정
사용자의 말: 이번 휴가에 어디 갈지 추천해 줘.
출력: 사용자의 휴가 계획. 사용자가 사는 곳, 여행 취향, 다녀온 곳
사용자의 말: ㅎㅎ 고마워
출력: 없음"""

AUGMENT_SYSTEM = """너는 기억 저장문을 다듬는 도구다. 사용자에 대해 저장된 사실 한 문장을 받는다.
같은 문장을 그대로 적고, 뒤에 괄호로 그 사실과 이어지는 넓은 말을 3~6개 붙여라.

규칙
- 원래 문장은 한 글자도 바꾸지 않는다. 날짜·시각·이름도 그대로 둔다.
- 넓은 말은 (1) 그 사실에 든 낱말의 윗말(예: 아메리카노 → 커피, 음료), (2) 그 사실이 영향을 주는 대상·상황(예: 땅콩 알레르기 → 견과류, 과자, 음식 고르기)이다.
- 새로운 사실이나 추측을 적지 않는다. 낱말만 쉼표로 나열한다.
- 설명 없이 결과 한 줄만 출력한다.

예시
입력: 사용자는 땅콩 알레르기가 있음.
출력: 사용자는 땅콩 알레르기가 있음. (견과류, 음식, 못 먹는 것, 간식, 건강)
입력: 3월 2일 오전 9시에 이사할 예정임.
출력: 3월 2일 오전 9시에 이사할 예정임. (일정, 집, 짐 정리, 계획)
입력: 사용자는 회계사로 일함.
출력: 사용자는 회계사로 일함. (직업, 하는 일, 회사, 업무)"""


# ---------------------------------------------------------------------------
# 1. 기록 읽기
# ---------------------------------------------------------------------------


def load_record(path: Path) -> dict:
    """many_run 기록에서 마지막 단계의 기억 전부와 질문을 꺼낸다. 기억은 질문마다 같고 거리만 다르다."""
    saved = json.loads(path.read_text(encoding="utf-8"))
    result = saved["result"]
    stage = next((s for s in reversed(result["stages"]) if s.get("probes")), None)
    if stage is None:
        raise ValueError(f"질문 기록이 없다: {path}")
    spec = result["scenario"]
    first = stage["probes"][0]["measure"]
    memories = [{k: v for k, v in row.items() if k != "distance"} for row in first["rows"]]
    probes = []
    for item in stage["probes"]:
        probe = spec["probes"][item["id"]]
        recorded = {row["event_id"]: row["distance"] for row in item["measure"]["rows"]}
        probes.append({"id": item["id"], "text": item["text"], "style": item.get("style", ""),
                       "target": probe.get("target") or [], "recorded": recorded})
    return {"name": path.stem, "stage": stage["id"], "today": first["today"], "memories": memories, "probes": probes,
            "judges": spec["facts"]}


# ---------------------------------------------------------------------------
# 2. 문장 바꾸기(LLM)와 임베딩. 둘 다 캐시에 저장한다
# ---------------------------------------------------------------------------


class Cache:
    """LLM 출력과 임베딩 벡터를 파일에 남긴다. 같은 입력은 다시 부르지 않는다."""

    def __init__(self, path: Path | None):
        self.path = path
        self.data: dict[str, Any] = {"text": {}, "vector": {}}
        if path is not None and path.exists():
            self.data = json.loads(path.read_text(encoding="utf-8"))
        self.calls = {"llm": 0, "embedding_requests": 0, "embedding_texts": 0}

    @staticmethod
    def key(*parts: Any) -> str:
        return hashlib.sha256("\x1f".join(str(p) for p in parts).encode("utf-8")).hexdigest()[:32]

    def save(self) -> None:
        if self.path is not None:
            self.path.write_text(json.dumps(self.data, ensure_ascii=False), encoding="utf-8")


def clean_rewrite(reply: str, original: str) -> tuple[str, bool]:
    """(검색에 쓸 문장, 모델이 '없음'이라고 했는가). 빈 답·'없음'이면 질문 원문으로 검색한다."""
    text = " ".join(reply.split())
    if text.startswith("출력:"):
        text = text[3:]
    text = text.strip("\"' ")
    if not text or text.rstrip(".") == NOTHING:
        return original, True
    return text, False


def clean_augment(reply: str, original: str) -> str:
    """원래 문장으로 시작하지 않으면(모델이 문장을 바꿨으면) 괄호 부분만 떼어 원래 문장 뒤에 붙인다. 괄호가 없으면 원래 문장 그대로."""
    text = " ".join(reply.split())
    if text.startswith("출력:"):
        text = text[3:].strip()
    if text.startswith(original) and len(text) > len(original):
        return text
    start, end = text.rfind("("), text.rfind(")")
    if 0 <= start < end:
        return f"{original} {text[start:end + 1]}"
    return original


async def transform_all(kind: str, system: str, texts: list[str], llm: Any, cache: Cache, concurrency: int = 2,
                        retries: int = 2) -> dict[str, dict]:
    """문장마다 LLM을 한 번 부른다. {원문: {"reply", "elapsed_ms", "model"}}. 실패하면 잠깐 쉬고 다시 부르고,
    끝내 안 되면 reply가 빈 문자열이고 error에 실패 종류가 남는다(그 문장은 원문 그대로 쓴다. 캐시에는 넣지 않는다)."""
    out: dict[str, dict] = {}
    gate = asyncio.Semaphore(concurrency)

    async def one(text: str) -> None:
        key = Cache.key(kind, getattr(llm, "model", ""), system, text)
        if key in cache.data["text"]:
            out[text] = cache.data["text"][key]
            return
        async with gate:
            for attempt in range(retries + 1):
                cache.calls["llm"] += 1
                try:
                    reply = await llm.complete([{"role": "system", "content": system}, {"role": "user", "content": text}])
                    entry = {"reply": reply.text, "elapsed_ms": reply.elapsed_ms, "model": reply.model}
                    break
                except Exception as exc:  # noqa: BLE001  실패는 기록하고 원문으로 내려간다
                    entry = {"reply": "", "elapsed_ms": getattr(exc, "elapsed_ms", None), "model": getattr(llm, "model", None),
                             "error": getattr(exc, "kind", type(exc).__name__)}
                    if attempt < retries:
                        await asyncio.sleep(BACKOFF_SECONDS * (attempt + 1))
        if not entry.get("error"):
            cache.data["text"][key] = entry
        out[text] = entry

    await asyncio.gather(*(one(text) for text in dict.fromkeys(texts)))
    return out


def make_embed_call(api_key: str, url: str, timeout: float = 30.0) -> Callable[[str, int | None, list[str]], list[list[float]]]:
    client = httpx.Client()

    def call(model: str, dimensions: int | None, texts: list[str]) -> list[list[float]]:
        body: dict[str, Any] = {"model": model, "input": texts}
        if dimensions is not None:
            body["dimensions"] = dimensions
        response = client.post(url, headers={"Authorization": f"Bearer {api_key}"}, json=body, timeout=timeout)
        if response.status_code != 200:
            raise RuntimeError(f"임베딩 API가 {response.status_code}로 답했다 (모델 {model})")
        items = sorted(response.json()["data"], key=lambda item: item["index"])
        return [[float(x) for x in item["embedding"]] for item in items]

    return call


def embed_all(model: str, dimensions: int | None, texts: list[str], call: Callable, cache: Cache, batch: int = 64) -> dict[str, list[float]]:
    """{문장: 단위 벡터}. 캐시에 없는 문장만 batch개씩 묶어 부른다."""
    unique = list(dict.fromkeys(texts))
    keys = {text: Cache.key("vec", model, dimensions, text) for text in unique}
    missing = [text for text in unique if keys[text] not in cache.data["vector"]]
    for start in range(0, len(missing), batch):
        chunk = missing[start:start + batch]
        cache.calls["embedding_requests"] += 1
        cache.calls["embedding_texts"] += len(chunk)
        for text, vector in zip(chunk, call(model, dimensions, chunk)):
            norm = math.sqrt(sum(x * x for x in vector)) or 1.0
            cache.data["vector"][keys[text]] = [round(x / norm, 6) for x in vector]
    return {text: cache.data["vector"][keys[text]] for text in unique}


def cosine_distance(a: list[float], b: list[float]) -> float:
    """단위 벡터끼리의 코사인 거리(0 같음 ~ 2 반대). pgvector의 <=>와 같은 값이다."""
    return 1.0 - sum(x * y for x, y in zip(a, b))


# ---------------------------------------------------------------------------
# 3. 방법 하나의 평가. 호출 없이 거리만으로 계산한다
# ---------------------------------------------------------------------------


def evaluate(record: dict, distances: dict[str, dict[int, float]], chars: dict[int, int] | None = None) -> dict:
    """distances[질문 id][event_id]로 질문마다 조회 결과를 계산하고 정답 기억의 거리·순위를 모은다."""
    today = date.fromisoformat(record["today"])
    judges = record["judges"]
    per_probe = []
    for probe in record["probes"]:
        rows = [dict(row, distance=distances[probe["id"]][row["event_id"]],
                     chars=(chars or {}).get(row["event_id"], row["chars"])) for row in record["memories"]]
        ranked = sorted(rows, key=lambda r: (r["distance"], -r["last_source_message_id"], r["event_id"]))
        rank = {row["event_id"]: index for index, row in enumerate(ranked, start=1)}
        final = set(many_run.simulate(rows, today, FLOOR, MAX_ITEMS, MAX_CHARS, GUARANTEE)["final"])
        window = {row["event_id"] for row in rows if row["in_window"]}
        targets = []
        for name in probe["target"]:
            ids = many_run.match_ids(judges[name], rows)
            if not ids:
                continue  # 저장되지 않은 정답 기억은 표현 차이의 문제가 아니다
            best = min(ids, key=lambda i: rank[i])
            targets.append({"fact": name, "distance": round(next(r["distance"] for r in rows if r["event_id"] == best), 4),
                            "rank": rank[best], "final": any(i in final for i in ids)})
        per_probe.append({"id": probe["id"], "style": probe["style"], "text": probe["text"], "targets": targets,
                          "final_count": len(final), "window_final": len(final & window),
                          "nearest": round(ranked[0]["distance"], 4) if ranked else None})

    pairs = [t for item in per_probe for t in item["targets"]]
    by_style: dict[str, dict] = {}
    for item in per_probe:
        group = by_style.setdefault(item["style"], {"probes": 0, "targets": 0, "final": 0, "final_count": 0})
        group["probes"] += 1
        group["targets"] += len(item["targets"])
        group["final"] += sum(t["final"] for t in item["targets"])
        group["final_count"] += item["final_count"]
    return {
        "targets": len(pairs), "final": sum(t["final"] for t in pairs),
        "top1": sum(t["rank"] == 1 for t in pairs), "top3": sum(t["rank"] <= 3 for t in pairs),
        "top10": sum(t["rank"] <= 10 for t in pairs),
        "median_distance": round(statistics.median(t["distance"] for t in pairs), 3) if pairs else None,
        "median_rank": statistics.median(t["rank"] for t in pairs) if pairs else None,
        "mean_final_count": round(sum(item["final_count"] for item in per_probe) / len(per_probe), 2),
        "by_style": by_style, "probes": per_probe,
    }


def run_record(record: dict, sentences: dict[str, dict[str, str]], vectors: dict[tuple, dict[str, list[float]]],
               variants: list[str]) -> dict:
    """방법마다 거리 표를 만들어 evaluate에 넘긴다.

    sentences: {"rewritten": {질문 원문: 바꾼 문장}, "augmented": {저장문: 넓은 말을 붙인 문장}}
    vectors:   {(모델, 차원): {문장: 벡터}}
    """
    out = {}
    for name in variants:
        q_kind, m_kind, model, dims = VARIANTS[name]
        table = vectors[(model, dims)]
        q_text = {p["id"]: p["text"] if q_kind == "question" else sentences["rewritten"][p["text"]] for p in record["probes"]}
        m_text = {m["event_id"]: m["content"] if m_kind == "memory" else sentences["augmented"][m["content"]] for m in record["memories"]}
        distances = {pid: {eid: cosine_distance(table[q], table[text]) for eid, text in m_text.items()} for pid, q in q_text.items()}
        chars = {eid: len(text) for eid, text in m_text.items()} if m_kind == "augmented" else None
        out[name] = evaluate(record, distances, chars)
    return out


def recorded_gap(record: dict, base: dict) -> float | None:
    """다시 임베딩한 base 거리와, 실행 때 서비스가 기록한 거리의 가장 큰 차이. 크면 다른 문장·모델을 쓴 것이다."""
    gaps = []
    for probe, item in zip(record["probes"], base["probes"]):
        for target in item["targets"]:
            ids = many_run.match_ids(record["judges"][target["fact"]], record["memories"])
            recorded = [probe["recorded"].get(i) for i in ids if probe["recorded"].get(i) is not None]
            if recorded:
                gaps.append(abs(min(recorded) - target["distance"]))
    return round(max(gaps), 4) if gaps else None


# ---------------------------------------------------------------------------
# 4. 요약
# ---------------------------------------------------------------------------


def render(run: dict, records: list[dict]) -> str:
    lines = [
        f"# 질문과 저장문의 표현 차이 줄이기: 방법 비교 실행 요약 ({run['run_id']})", "",
        f"- 조회 규칙: 하한 {FLOOR} + 가장 가까운 {GUARANTEE}건 보장 · 예산 {MAX_ITEMS}건·{MAX_CHARS}자 (서비스와 같은 계산)",
        f"- 모델: 질문 바꾸기 {run['models'].get('rewrite')} · 넓은 말 붙이기 {run['models'].get('augment')} · 임베딩 {SMALL} / {LARGE}",
        f"- 이번 실행의 GMS 호출: LLM {run['calls']['llm']}회 · 임베딩 요청 {run['calls']['embedding_requests']}회(문장 {run['calls']['embedding_texts']}개). 나머지는 캐시",
        f"- 질문 바꾸기 LLM 지연: 중앙값 {run['rewrite_latency_ms'].get('median')}ms · 최대 {run['rewrite_latency_ms'].get('max')}ms (채팅마다 더해지는 시간)",
        f"- 넓은 말을 붙인 저장문의 길이: 평균 {run['augment_chars'].get('before')}자 → {run['augment_chars'].get('after')}자",
    ]
    errors = run.get("transform_errors") or {}
    if errors.get("rewrite") or errors.get("augment"):
        lines.append(f"- **LLM 호출 실패**: 질문 바꾸기 {errors['rewrite']}개 · 넓은 말 붙이기 {errors['augment']}개 ({', '.join(errors['kinds'])}). "
                     "실패한 문장은 원문 그대로 계산했으므로 (가)·(나)의 숫자가 실제보다 낮게 나온다")
    lines.append(f"- 질문 바꾸기에서 모델이 '사용자에 대한 사실이 필요 없다'고 답한 질문: {run.get('rewrite_nothing')}개 (원문으로 검색)")
    if run.get("skipped"):
        lines.append(f"- **측정하지 못한 방법**: {', '.join(f'{k}({v})' for k, v in run['skipped'].items())}")
    for record in records:
        results = record["results"]
        styles = sorted({s for r in results.values() for s, g in r["by_style"].items() if g["targets"]})
        chat = "chat" in {s for r in results.values() for s in r["by_style"]}
        lines += ["", f"## {record['name']} ({record['stage']} 단계, 기억 {record['memory_count']}건, 질문 {record['probe_count']}개)", "",
                  f"다시 임베딩한 '지금 그대로'와 실행 때 기록한 거리의 가장 큰 차이: {record['recorded_gap']}", "",
                  "| 방법 | 정답이 최종 조회에 듦 | " + " | ".join(styles) + " | 정답 1위 | 3위 안 | 10위 안 | 정답 거리 중앙값 | 정답 순위 중앙값 | 최종 건수 평균 |"
                  + (" 잡담 최종 건수 평균 |" if chat else ""),
                  "| --- | --- | " + " | ".join("---" for _ in styles) + " | --- | --- | --- | ---: | ---: | ---: |" + (" ---: |" if chat else "")]
        for name, r in results.items():
            cells = [f"{r['by_style'][s]['final']}/{r['by_style'][s]['targets']}" if s in r["by_style"] else "-" for s in styles]
            row = (f"| {VARIANT_LABELS[name]} | {r['final']}/{r['targets']} | " + " | ".join(cells) +
                   f" | {r['top1']} | {r['top3']} | {r['top10']} | {r['median_distance']} | {r['median_rank']} | {r['mean_final_count']} |")
            if chat:
                group = r["by_style"]["chat"]
                row += f" {group['final_count'] / group['probes']:.1f} |"
            lines.append(row)

        names = list(results)
        lines += ["", "### 질문별 정답 기억의 거리 / 순위 (최종 조회에 들면 O)", "",
                  "| 질문 | 정답 기억 | " + " | ".join(VARIANT_LABELS[n] for n in names) + " |",
                  "| --- | --- | " + " | ".join("---" for _ in names) + " |"]
        base_probes = results[names[0]]["probes"]
        for index, item in enumerate(base_probes):
            for t_index, target in enumerate(item["targets"]):
                cells = []
                for name in names:
                    t = results[name]["probes"][index]["targets"][t_index]
                    cells.append(f"{t['distance']:.2f} / {t['rank']}위 {'O' if t['final'] else 'X'}")
                lines.append(f"| {item['id']} {item['text'][:20]} | {target['fact']} | " + " | ".join(cells) + " |")

        lines += ["", "### 바꾼 문장", "", "| 질문 | (가) 서술문 |", "| --- | --- |"]
        for probe in record["probes"]:
            lines.append(f"| {probe['id']} {probe['text']} | {'(호출 실패 → 원문으로 검색)' if probe.get('failed') else '(없음 → 원문으로 검색)' if probe['nothing'] else probe['rewritten']} |")
        lines += ["", "| 저장문 | (나) 붙인 넓은 말 |", "| --- | --- |"]
        for memory in record["memories"]:
            added = memory["augmented"][len(memory["content"]):].strip() if memory["augmented"].startswith(memory["content"]) else memory["augmented"]
            lines.append(f"| {memory['content']} | {'(호출 실패)' if memory.get('failed') else added or '(붙이지 못함)'} |")
    return "\n".join(lines) + "\n"


# ---------------------------------------------------------------------------
# 5. 실행
# ---------------------------------------------------------------------------


async def run(records: list[dict], rewrite_llm: Any, augment_llm: Any, embed_call: Callable, cache: Cache,
              variants: list[str], on_progress: Callable[[str], None] = print) -> tuple[dict, list[dict]]:
    """기록 여러 개를 한 번에 처리한다. (실행 정보, 기록별 결과)."""
    questions = [p["text"] for record in records for p in record["probes"]]
    contents = [m["content"] for record in records for m in record["memories"]]
    need_rewrite = any(VARIANTS[v][0] == "rewritten" for v in variants)
    need_augment = any(VARIANTS[v][1] == "augmented" for v in variants)

    rewritten: dict[str, dict] = await transform_all("rewrite", REWRITE_SYSTEM, questions, rewrite_llm, cache) if need_rewrite else {}
    augmented: dict[str, dict] = await transform_all("augment", AUGMENT_SYSTEM, contents, augment_llm, cache) if need_augment else {}
    cache.save()
    on_progress(f"문장 바꾸기 끝: 질문 {len(rewritten)}개 · 저장문 {len(augmented)}개 (LLM 호출 {cache.calls['llm']}회)")

    rewrite_clean = {q: clean_rewrite(entry["reply"], q) for q, entry in rewritten.items()}
    sentences = {"rewritten": {q: text for q, (text, _) in rewrite_clean.items()},
                 "augmented": {c: clean_augment(entry["reply"], c) for c, entry in augmented.items()}}

    vectors: dict[tuple, dict[str, list[float]]] = {}
    skipped: dict[str, str] = {}
    usable: list[str] = []
    for name in variants:
        _, _, model, dims = VARIANTS[name]
        if (model, dims) not in vectors:
            texts = questions + contents
            if model == SMALL:
                texts += list(sentences["rewritten"].values()) + list(sentences["augmented"].values())
            try:
                vectors[(model, dims)] = embed_all(model, dims, texts, embed_call, cache)
                cache.save()
            except Exception as exc:  # noqa: BLE001  모델이 열려 있지 않으면 그 방법만 건너뛴다
                skipped[name] = str(exc)[:120]
                continue
        usable.append(name)
    on_progress(f"임베딩 끝: 요청 {cache.calls['embedding_requests']}회 · 문장 {cache.calls['embedding_texts']}개")

    out_records = []
    for record in records:
        results = run_record(record, sentences, vectors, usable)
        out_records.append({
            "name": record["name"], "stage": record["stage"], "memory_count": len(record["memories"]),
            "probe_count": len(record["probes"]), "results": results,
            "recorded_gap": recorded_gap(record, results["base"]) if "base" in results else None,
            "probes": [{"id": p["id"], "text": p["text"], "style": p["style"],
                        "rewritten": sentences["rewritten"].get(p["text"], p["text"]),
                        "nothing": rewrite_clean.get(p["text"], ("", False))[1] and not rewritten.get(p["text"], {}).get("error"),
                        "failed": bool(rewritten.get(p["text"], {}).get("error"))} for p in record["probes"]],
            "memories": [{"event_id": m["event_id"], "content": m["content"],
                          "augmented": sentences["augmented"].get(m["content"], m["content"]),
                          "failed": bool(augmented.get(m["content"], {}).get("error"))} for m in record["memories"]],
        })

    latencies = [entry["elapsed_ms"] for entry in rewritten.values() if entry.get("elapsed_ms")]
    before = [len(c) for c in sentences["augmented"]]
    after = [len(text) for text in sentences["augmented"].values()]
    info = {
        "ran_at": datetime.now(timezone.utc).isoformat(), "variants": usable, "skipped": skipped, "calls": dict(cache.calls),
        "models": {"rewrite": getattr(rewrite_llm, "model", None), "augment": getattr(augment_llm, "model", None)},
        "rewrite_latency_ms": {"median": int(statistics.median(latencies)) if latencies else None, "max": max(latencies) if latencies else None},
        "rewrite_nothing": sum(1 for q, (_, flag) in rewrite_clean.items() if flag and not rewritten[q].get("error")),
        "transform_errors": {"rewrite": sum(1 for entry in rewritten.values() if entry.get("error")),
                             "augment": sum(1 for entry in augmented.values() if entry.get("error")),
                             "kinds": sorted({str(entry["error"]) for entry in [*rewritten.values(), *augmented.values()] if entry.get("error")})},
        "augment_chars": {"before": round(statistics.mean(before), 1) if before else None,
                          "after": round(statistics.mean(after), 1) if after else None},
    }
    return info, out_records


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__.split("\n")[0])
    parser.add_argument("--record", action="append", default=[], help="eval/results의 기록 이름(.json 없이). 여러 번 가능")
    parser.add_argument("--variant", action="append", default=[], choices=list(VARIANTS), help="이 방법만. 없으면 전부")
    parser.add_argument("--run-id", default="phrasing-gap")
    parser.add_argument("--no-cache", action="store_true", help="캐시를 쓰지 않는다(매번 호출)")
    parser.add_argument("--dry-run", action="store_true", help="호출하지 않고 예상 호출 수만 보여 준다")
    args = parser.parse_args()

    names = args.record or DEFAULT_RECORDS
    try:
        records = [load_record(RESULTS_DIR / f"{name}.json") for name in names]
    except (OSError, ValueError, KeyError) as exc:
        parser.error(f"기록을 읽지 못했다: {exc}")
    variants = args.variant or list(VARIANTS)
    if "base" not in variants:
        variants.insert(0, "base")
    questions = {p["text"] for r in records for p in r["probes"]}
    contents = {m["content"] for r in records for m in r["memories"]}

    if args.dry_run:
        llm_calls = (len(questions) if any(VARIANTS[v][0] == "rewritten" for v in variants) else 0) + \
                    (len(contents) if any(VARIANTS[v][1] == "augmented" for v in variants) else 0)
        spaces = {(VARIANTS[v][2], VARIANTS[v][3]) for v in variants}
        texts = sum(len(questions) + len(contents) + (llm_calls if model == SMALL else 0) for model, _ in spaces)
        for record in records:
            print(f"{record['name']}: {record['stage']} 단계 · 기억 {len(record['memories'])}건 · 질문 {len(record['probes'])}개")
        print(f"방법 {variants}")
        print(f"예상 호출(캐시가 비어 있을 때): LLM {llm_calls}회 · 임베딩 문장 약 {texts}개(요청 {len(spaces)}~{math.ceil(texts / 64) + len(spaces)}회) · 채팅 0회")
        return 0

    settings = get_settings()
    if settings.gms_api_key is None or not settings.gms_api_key.get_secret_value():
        parser.error("GMS_API_KEY가 필요하다 (.env)")
    from app.memory.llm import get_extract_llm, get_gate_llm

    base_url = (settings.gms_base_url or DEFAULT_GMS_BASE_URL).rstrip("/")
    embed_call = make_embed_call(settings.gms_api_key.get_secret_value(), settings.embedding_url or f"{base_url}/embeddings")
    cache = Cache(None if args.no_cache else RESULTS_DIR / f"{args.run_id}-cache.json")
    started = time.monotonic()
    # 질문 바꾸기는 채팅 경로에 들어갈 호출이라 빠른 모델(게이트), 넓은 말 붙이기는 저장할 때의 호출이라 추출 모델을 쓴다.
    info, out_records = asyncio.run(run(records, get_gate_llm(), get_extract_llm(), embed_call, cache, variants))
    info.update({"run_id": args.run_id, "records": names, "elapsed_seconds": round(time.monotonic() - started, 1)})

    (RESULTS_DIR / f"{args.run_id}.json").write_text(
        json.dumps({"run": info, "records": out_records}, ensure_ascii=False, indent=1), encoding="utf-8")
    summary = render(info, out_records)
    (RESULTS_DIR / f"{args.run_id}.md").write_text(summary, encoding="utf-8")
    print("\n" + summary)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
