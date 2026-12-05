"""eval/phrasing_gap.py 단위 테스트 (S15P31C109-371). GMS·DB를 부르지 않는다."""

from __future__ import annotations

import asyncio
import importlib.util
import json
import sys
from pathlib import Path
from types import SimpleNamespace

import pytest

ROOT = Path(__file__).resolve().parents[1]


def _load(name: str):
    sys.path.insert(0, str(ROOT / "eval"))
    spec = importlib.util.spec_from_file_location(name, ROOT / "eval" / f"{name}.py")
    module = importlib.util.module_from_spec(spec)
    sys.modules[name] = module
    spec.loader.exec_module(module)
    return module


gap = _load("phrasing_gap")

WORDS = ["유당", "라떼", "강아지", "보리"] + [f"낱말{i}" for i in range(10)]


def fake_embed_call(fail_model: str | None = None):
    """문장에 든 낱말마다 한 칸을 켠 벡터. 같은 낱말이 있으면 가깝다."""
    calls: list[tuple[str, int | None, int]] = []

    def call(model: str, dimensions: int | None, texts: list[str]) -> list[list[float]]:
        calls.append((model, dimensions, len(texts)))
        if model == fail_model:
            raise RuntimeError("임베딩 API가 404로 답했다")
        return [[0.1] + [1.0 if word in text else 0.0 for word in WORDS] for text in texts]

    call.calls = calls  # type: ignore[attr-defined]
    return call


class FakeLlm:
    def __init__(self, model: str, answers: dict[str, str], default: str = "", fail: dict[str, int] | None = None):
        self.model, self.answers, self.default = model, answers, default
        self.seen: list[str] = []
        self.fail = dict(fail or {})  # 문장 → 앞으로 실패할 횟수

    async def complete(self, messages: list[dict[str, str]]):
        text = messages[-1]["content"]
        self.seen.append(text)
        if self.fail.get(text, 0) > 0:
            self.fail[text] -= 1
            error = RuntimeError("429")
            error.kind = "http_429"  # type: ignore[attr-defined]
            raise error
        return SimpleNamespace(text=self.answers.get(text, self.default), elapsed_ms=120, model=self.model)


def _row(event_id: int, content: str) -> dict:
    return {"event_id": event_id, "version": 1, "kind": "fact", "content": content, "chars": len(content), "event_date": None,
            "event_time": None, "event_state": None, "pending_review": False, "in_window": False,
            "last_source_message_id": event_id, "distance": 0.5}


@pytest.fixture
def record_file(tmp_path: Path) -> Path:
    """기억 12건(지름길 밖). 정답 둘: 유당불내증(질문에 같은 낱말이 없음), 강아지 보리(질문에 같은 낱말이 있음)."""
    rows = [_row(1, "사용자는 유당불내증이 있음."), _row(2, "보리라는 이름의 강아지를 키움.")]
    rows += [_row(10 + i, f"사용자는 낱말{i}을 좋아함.") for i in range(10)]
    probes = {
        "Q1": {"id": "Q1", "style": "broad", "text": "카페 왔는데 라떼 시킬까?", "target": ["lactose"]},
        "Q2": {"id": "Q2", "style": "direct", "text": "우리 집 강아지 이름 뭐였지?", "target": ["dog"]},
        "Q3": {"id": "Q3", "style": "chat", "text": "ㅎㅎ 그러게", "target": []},
    }
    stage = {"id": "S3", "probes": [{"id": pid, "text": p["text"], "style": p["style"],
                                     "measure": {"today": "2026-11-12", "rows": rows}} for pid, p in probes.items()]}
    saved = {"run": {}, "result": {"stages": [{"id": "S1", "probes": []}, stage],
                                   "scenario": {"probes": probes, "facts": {"lactose": {"contains": ["유당"]}, "dog": {"contains": ["보리"]}}}}}
    path = tmp_path / "many-test.json"
    path.write_text(json.dumps(saved, ensure_ascii=False), encoding="utf-8")
    return path


REWRITES = {"카페 왔는데 라떼 시킬까?": "사용자가 라떼를 마시려 함. 유당, 못 먹는 음식", "ㅎㅎ 그러게": "없음"}
AUGMENTS = {"사용자는 유당불내증이 있음.": "사용자는 유당불내증이 있음. (우유, 라떼, 유제품)"}


def _run(record_file: Path, cache: "gap.Cache | None" = None, embed=None, variants: list[str] | None = None):
    record = gap.load_record(record_file)
    rewrite, augment = FakeLlm("luna", REWRITES, default="사용자가 키우는 강아지의 이름"), FakeLlm("sol", AUGMENTS, default="(낱말)")
    cache = cache or gap.Cache(None)
    embed = embed or fake_embed_call()
    info, records = asyncio.run(gap.run([record], rewrite, augment, embed, cache, variants or list(gap.VARIANTS), on_progress=lambda _: None))
    return info, records, rewrite, augment, embed, cache


def test_load_record_takes_last_stage_memories_and_probes(record_file: Path):
    record = gap.load_record(record_file)
    assert record["stage"] == "S3" and len(record["memories"]) == 12 and "distance" not in record["memories"][0]
    assert [p["id"] for p in record["probes"]] == ["Q1", "Q2", "Q3"] and record["probes"][0]["target"] == ["lactose"]
    assert record["probes"][0]["recorded"][1] == 0.5


def test_clean_rewrite_and_augment_fall_back_to_original():
    assert gap.clean_rewrite("없음.", "ㅎㅎ") == ("ㅎㅎ", True) and gap.clean_rewrite("", "ㅎㅎ") == ("ㅎㅎ", True)
    assert gap.clean_rewrite('출력: "사용자의 생일 날짜"', "생일 언제지") == ("사용자의 생일 날짜", False)
    original = "사용자는 회계사로 일함."
    assert gap.clean_augment(f"{original} (직업, 회사)", original) == f"{original} (직업, 회사)"
    assert gap.clean_augment("사용자는 회계사임 (직업, 회사)", original) == f"{original} (직업, 회사)"  # 문장을 바꿨으면 괄호만 쓴다
    assert gap.clean_augment("직업, 회사", original) == original                                      # 괄호가 없으면 붙이지 않는다


def test_rewrite_and_augment_each_bring_the_far_target_closer(record_file: Path):
    info, records, rewrite, augment, _, _ = _run(record_file)
    results = records[0]["results"]
    assert list(results) == list(gap.VARIANTS) and info["skipped"] == {}

    def lactose(name: str) -> dict:
        return results[name]["probes"][0]["targets"][0]

    assert lactose("base")["final"] is False                                    # 질문에 같은 낱말이 없어 멀다
    assert lactose("rewrite")["rank"] == 1 and lactose("rewrite")["final"] is True
    assert lactose("augment")["rank"] == 1 and lactose("augment")["distance"] < lactose("base")["distance"]
    assert lactose("both")["distance"] < lactose("rewrite")["distance"]
    assert results["base"]["final"] == 1 and results["rewrite"]["final"] == 2 and results["rewrite"]["targets"] == 2
    assert results["base"]["by_style"]["chat"]["probes"] == 1 and results["base"]["top1"] == 1

    assert len(rewrite.seen) == 3 and len(augment.seen) == 12                    # 질문·저장문마다 한 번
    assert info["calls"]["llm"] == 15 and info["rewrite_nothing"] == 1           # "ㅎㅎ 그러게"는 없음 → 원문으로 검색
    assert records[0]["probes"][2]["nothing"] is True and records[0]["probes"][2]["rewritten"] == "ㅎㅎ 그러게"
    assert records[0]["memories"][0]["augmented"].endswith("(우유, 라떼, 유제품)")
    assert info["augment_chars"]["after"] > info["augment_chars"]["before"]
    assert records[0]["recorded_gap"] is not None


def test_cache_avoids_second_calls_and_large_model_failure_skips_only_that_variant(record_file: Path, tmp_path: Path):
    cache_path = tmp_path / "cache.json"
    _run(record_file, cache=gap.Cache(cache_path))
    info, _, rewrite, augment, embed, _ = _run(record_file, cache=gap.Cache(cache_path))
    assert info["calls"] == {"llm": 0, "embedding_requests": 0, "embedding_texts": 0}
    assert rewrite.seen == [] and augment.seen == [] and embed.calls == []

    info, records, _, _, _, _ = _run(record_file, embed=fake_embed_call(fail_model=gap.LARGE))
    assert set(info["skipped"]) == {"large", "large-1536"} and "404" in info["skipped"]["large"]
    assert list(records[0]["results"]) == ["base", "rewrite", "augment", "both"]


def test_render_lists_variants_changed_sentences_and_skips(record_file: Path):
    info, records, _, _, _, _ = _run(record_file, embed=fake_embed_call(fail_model=gap.LARGE))
    info["run_id"] = "t"
    text = gap.render(info, records)
    for needle in ("(가) 질문을 서술문으로", "(나) 저장문에 넓은 말", "측정하지 못한 방법", "(없음 → 원문으로 검색)",
                   "(우유, 라떼, 유제품)", "잡담 최종 건수 평균", "| Q1 카페 왔는데 라떼 시킬까? | lactose |"):
        assert needle in text


def test_failed_llm_calls_are_retried_then_reported_not_mistaken_for_nothing(record_file: Path, monkeypatch: pytest.MonkeyPatch):
    monkeypatch.setattr(gap, "BACKOFF_SECONDS", 0)
    record = gap.load_record(record_file)
    latte, dog = "카페 왔는데 라떼 시킬까?", "우리 집 강아지 이름 뭐였지?"
    rewrite = FakeLlm("luna", REWRITES, default="사용자가 키우는 강아지의 이름", fail={latte: 1, dog: 99})  # 한 번 실패 / 계속 실패
    out = asyncio.run(gap.transform_all("rewrite", gap.REWRITE_SYSTEM, [latte, dog], rewrite, gap.Cache(None)))
    assert out[latte]["reply"].startswith("사용자가 라떼") and "error" not in out[latte]   # 다시 불러 성공
    assert out[dog]["reply"] == "" and out[dog]["error"] == "http_429" and rewrite.seen.count(dog) == 3

    info, records = asyncio.run(gap.run([record], FakeLlm("luna", REWRITES, fail={dog: 99}), FakeLlm("sol", AUGMENTS, default="(낱말)"),
                                        fake_embed_call(), gap.Cache(None), ["base", "rewrite"], on_progress=lambda _: None))
    assert info["transform_errors"] == {"rewrite": 1, "augment": 0, "kinds": ["http_429"]} and info["rewrite_nothing"] == 1
    q2 = records[0]["probes"][1]
    assert q2["failed"] is True and q2["nothing"] is False and q2["rewritten"] == dog       # 실패는 '없음'과 구분한다
    info["run_id"] = "t"
    text = gap.render(info, records)
    assert "LLM 호출 실패" in text and "(호출 실패 → 원문으로 검색)" in text
