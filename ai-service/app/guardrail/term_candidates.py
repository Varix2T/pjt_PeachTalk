"""명시된 로컬 차단 목록과 문맥 검사용 참고 목록을 구분해 찾는다."""

import json
import re
import unicodedata
from functools import lru_cache
from pathlib import Path

from app.core.errors import AppError

_MAX_CANDIDATES = 32
_TERMS_PATH = Path(__file__).with_name("candidate_terms.json")


def _normalize(text: str) -> str:
    return "".join(char for char in unicodedata.normalize("NFKC", text).casefold() if char.isalnum())


@lru_cache
def _candidate_terms(*, group: str = "candidate_terms") -> tuple[tuple[str, str], ...]:
    try:
        config = json.loads(_TERMS_PATH.read_text(encoding="utf-8"))
        terms = config["candidate_terms"]
        local_terms = config["local_block_terms"]
        whole_message_terms = config.get("whole_message_block_terms", [])
        for values in (terms, local_terms):
            if not isinstance(values, list) or not values or any(
                not isinstance(term, str) or not _normalize(term) for term in values
            ):
                raise ValueError("invalid terms")
        if not isinstance(whole_message_terms, list) or any(
            not isinstance(term, str) or not _normalize(term) for term in whole_message_terms
        ):
            raise ValueError("invalid whole-message terms")
        if not {_normalize(term) for term in local_terms + whole_message_terms} <= {_normalize(term) for term in terms}:
            raise ValueError("block terms must also be inspection candidates")
        groups = {"candidate_terms": terms, "local_block_terms": local_terms,
                  "whole_message_block_terms": whole_message_terms}
        unique = {}
        for term in groups[group]:
            unique.setdefault(_normalize(term), term)
        # 긴 표현을 먼저 찾아 짧은 부분 일치 항목이 검출 상한을 채우지 않게 한다.
        return tuple(sorted(unique.items(), key=lambda item: (-len(item[0]), item[0])))
    except (OSError, UnicodeError, ValueError, KeyError, TypeError):
        raise AppError("GUARDRAIL_NOT_CONFIGURED", "검사 후보 목록을 읽을 수 없습니다.", 503) from None


def find_candidate_terms(text: str, *, standalone_only: bool = False) -> list[str]:
    normalized = _normalize(text)
    boundary_text = unicodedata.normalize("NFKC", text).casefold()
    matches = []
    if standalone_only:
        matches = [original for term, original in _candidate_terms(group="whole_message_block_terms")
                   if term == normalized]
        if matches:
            return matches[:_MAX_CANDIDATES]
    entries = _candidate_terms(group="local_block_terms") if standalone_only else _candidate_terms()
    for term, original in entries:
        if term in normalized:
            if standalone_only:
                # 문자 사이의 공백·기호 우회는 찾되 다른 단어 내부는 즉시 차단하지 않는다.
                # 조사·어미가 붙어 경계가 불분명한 표현은 원문과 후보를 GMS에 넘긴다.
                pattern = r"(?<![^\W_])" + r"[\W_]*".join(map(re.escape, term)) + r"(?![^\W_])"
                if re.search(pattern, boundary_text) is None:
                    continue
            matches.append(original)
            if len(matches) == _MAX_CANDIDATES:
                break
    return matches


def build_inspection_payload(text: str, *, candidate_terms: list[str] | None = None) -> str:
    """원문을 보존한다. 이미 찾은 후보를 받으면 목록을 다시 검색하지 않는다."""
    return json.dumps(
        {"text": text, "candidate_terms": find_candidate_terms(text) if candidate_terms is None else candidate_terms},
        ensure_ascii=False,
    )
