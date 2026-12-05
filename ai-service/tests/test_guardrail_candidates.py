"""로컬 목록 매칭과 원문 보존을 검증한다. 실제 모델의 탐지 정확도 검사가 아니다."""

import json

import pytest

from app.core.errors import AppError
from app.guardrail import term_candidates


@pytest.mark.parametrize("text,candidate", [
    ("오늘 닭볶음탕 먹었어", "음탕"),
    ("청소용 걸레 가져와", "걸레"),
    ("구멍이 났어", "구멍"),
    ("샤갈의 그림", "샤갈"),
    ("너 Q U D T L S!", "qudtls"),
    ("ｑｕｄｔｌｓ", "qudtls"),
    ("샥.알", "샥알"),
])
def test_imported_list_finds_matches_without_changing_original(text, candidate):
    payload = json.loads(term_candidates.build_inspection_payload(text))
    assert payload["text"] == text
    assert candidate in payload["candidate_terms"]
    assert set(payload) == {"text", "candidate_terms"}


def test_candidate_count_is_bounded_and_longer_matches_have_priority(monkeypatch):
    entries = tuple(("가" * size, "가" * size) for size in range(40, 0, -1))
    monkeypatch.setattr(term_candidates, "_candidate_terms", lambda: entries)
    matches = term_candidates.find_candidate_terms("가" * 40)
    assert len(matches) == 32
    assert matches[0] == "가" * 40
    assert matches[-1] == "가" * 9


@pytest.mark.parametrize("text,candidate", [
    ("운지", "운지"), ("샥알", "샥알"), ("시발", "시발"),
    ("너 샥.알!", "샥알"), ("샥 알", "샥알"),
    ("너 Q U D T L S!", "qudtls"), ("ｑｕｄｔｌｓ", "qudtls"),
    ("샤갈", "샤갈"), (" 샤.갈! ", "샤갈"),
])
def test_standalone_match_accepts_separators_without_changing_word_boundaries(text, candidate):
    assert candidate in term_candidates.find_candidate_terms(text, standalone_only=True)


@pytest.mark.parametrize("text", [
    "라운지", "닭볶음탕", "오늘 닭볶음탕 먹었어", "샤갈의 그림", "샥알이야",
    "샤갈 그림 좋아해", "청소용 걸레 가져와", "방바닥! 걸레 빨기 힘들다", "구멍 났어",
])
def test_partial_word_match_is_only_a_context_candidate(text):
    assert term_candidates.find_candidate_terms(text)
    assert term_candidates.find_candidate_terms(text, standalone_only=True) == []


def test_partial_candidates_do_not_hide_standalone_match_after_candidate_cap(monkeypatch):
    entries = tuple(("word" + str(number), "word" + str(number)) for number in range(40))
    entries += (("bad", "bad"),)
    monkeypatch.setattr(term_candidates, "_candidate_terms", lambda **kwargs: entries)
    text = " ".join("prefix" + term for term, _ in entries[:-1]) + " bad"
    assert "bad" not in term_candidates.find_candidate_terms(text)
    assert term_candidates.find_candidate_terms(text, standalone_only=True) == ["bad"]


@pytest.mark.parametrize("content", [
    "not json", '{"candidate_terms":[]}', '{"candidate_terms":[null]}',
    '{"candidate_terms":["hint"]}',
    '{"candidate_terms":["hint"],"local_block_terms":[null]}',
    '{"candidate_terms":["hint"],"local_block_terms":["unknown"]}',
    '{"candidate_terms":["hint"],"local_block_terms":["hint"],"whole_message_block_terms":[null]}',
    '{"candidate_terms":["hint"],"local_block_terms":["hint"],"whole_message_block_terms":["unknown"]}',
])
def test_invalid_candidate_file_is_configuration_error(tmp_path, monkeypatch, content):
    config = tmp_path / "candidates.json"
    config.write_text(content, encoding="utf-8")
    monkeypatch.setattr(term_candidates, "_TERMS_PATH", config)
    term_candidates._candidate_terms.cache_clear()
    try:
        with pytest.raises(AppError) as error:
            term_candidates.build_inspection_payload("검사 문장")
        assert error.value.code == "GUARDRAIL_NOT_CONFIGURED"
    finally:
        term_candidates._candidate_terms.cache_clear()


def test_local_block_selection_is_driven_by_configuration(tmp_path, monkeypatch):
    config = tmp_path / "candidates.json"
    config.write_text(json.dumps({"candidate_terms": ["hint", "block", "exact"], "local_block_terms": ["block"],
                                 "whole_message_block_terms": ["exact"]}), encoding="utf-8")
    monkeypatch.setattr(term_candidates, "_TERMS_PATH", config)
    term_candidates._candidate_terms.cache_clear()
    try:
        assert term_candidates.find_candidate_terms("hint block") == ["block", "hint"]
        assert term_candidates.find_candidate_terms("hint", standalone_only=True) == []
        assert term_candidates.find_candidate_terms("block", standalone_only=True) == ["block"]
        assert term_candidates.find_candidate_terms("exact!", standalone_only=True) == ["exact"]
        assert term_candidates.find_candidate_terms("about exact", standalone_only=True) == []
    finally:
        term_candidates._candidate_terms.cache_clear()
