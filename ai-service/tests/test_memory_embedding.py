"""임베딩 저장·의미 검색 테스트 (S15P31C109-82).

두 묶음이다.
- GmsEmbedder: 가짜 HTTP 서버(httpx.MockTransport)로 요청 모양·응답 검증·실패 처리를 본다. GMS를 부르지 않는다.
- 저장·검색: 실제 개발 DB를 쓰고 끝나면 되돌린다. 임베딩은 FakeEmbedder(글자 2개씩 세기)로 만든다.
  같은 말이 들어 있으면 가까워지므로 "관련 취향이 먼저 나오는가"를 GMS 없이 확인할 수 있다.
  실제 모델의 거리 분포·하한은 별도 측정(docs/memory-eval-guide.md)에서 다룬다.

면접 예시: 사용자 A가 메시지 101에서 일정 1개·취향 2개를 말한다.
"""

import math
import re
import zlib
from datetime import date, time

import httpx
import pytest
from sqlalchemy.orm import Session

from app.core.errors import AppError
from app.memory import service
from app.memory.embedding import EmbeddingError, GmsEmbedder, embed_or_none
from app.memory.models import EMBEDDING_DIMENSIONS, MemoryEvent
from app.memory.schemas import MemoryEventChange, MemoryEventCreate

USER_A = 990_001
USER_B = 990_002
CHAR_1 = 990_101
CHAR_2 = 990_102


class FakeEmbedder:
    """글자 2개씩(바이그램) 등장 횟수를 벡터로 만든다. 결정적이고 GMS를 부르지 않는다."""

    model = "fake-bigram"

    def embed(self, texts: list[str]) -> list[list[float]]:
        return [self._vector(text) for text in texts]

    @staticmethod
    def _vector(text: str) -> list[float]:
        vector = [0.0] * EMBEDDING_DIMENSIONS
        normalized = re.sub(r"\s+", " ", text.strip())
        for i in range(len(normalized) - 1):
            bigram = normalized[i : i + 2].encode("utf-8")
            vector[zlib.crc32(bigram) % EMBEDDING_DIMENSIONS] += 1.0
        norm = math.sqrt(sum(x * x for x in vector)) or 1.0
        return [x / norm for x in vector]


class FailingEmbedder:
    model = "broken"

    def embed(self, texts: list[str]) -> list[list[float]]:
        raise EmbeddingError("연결 실패(테스트)")


def _message_101(user_id: int = USER_A, character_id: int = CHAR_1) -> list[MemoryEventCreate]:
    common = dict(user_id=user_id, character_id=character_id, source_message_id=101)
    return [
        MemoryEventCreate(
            **common,
            kind="schedule",
            event_key="interview:피치회사",
            content="10월 19일 오후 2시 피치회사 면접",
            event_date=date(2026, 10, 19),
            event_time=time(14, 0),
        ),
        MemoryEventCreate(**common, kind="preference", event_key="food:매운음식", content="매운 음식을 잘 못 먹음"),
        MemoryEventCreate(
            **common, kind="preference", event_key="food:순한로제떡볶이", content="순한 로제 떡볶이는 좋아함"
        ),
    ]


def _save_message_101(session: Session, embedder, **owner) -> list[int]:
    return [service.create_event(session, request, embedder).event_id for request in _message_101(**owner)]


# --- GmsEmbedder (HTTP 가짜 서버) -----------------------------------------------


def _embedder_with(handler) -> GmsEmbedder:
    client = httpx.Client(transport=httpx.MockTransport(handler))
    return GmsEmbedder(api_key="test-key", url="https://gms.test/v1/embeddings", model="text-embedding-3-small", client=client)


def test_gms_embedder_sends_model_and_inputs_and_returns_vectors_in_order() -> None:
    seen = {}

    def handler(request: httpx.Request) -> httpx.Response:
        seen["auth"] = request.headers.get("Authorization")
        seen["body"] = request.read()
        import json

        body = json.loads(seen["body"])
        seen["json"] = body
        # 응답 순서를 일부러 뒤집는다. index로 되돌려야 한다.
        return httpx.Response(
            200,
            json={
                "model": body["model"],
                "data": [
                    {"index": 1, "embedding": [1.0] * EMBEDDING_DIMENSIONS},
                    {"index": 0, "embedding": [0.0] * EMBEDDING_DIMENSIONS},
                ],
                "usage": {"prompt_tokens": 10, "total_tokens": 10},
            },
        )

    vectors = _embedder_with(handler).embed(["첫째 ", "둘째"])

    assert seen["auth"] == "Bearer test-key"
    assert seen["json"] == {"model": "text-embedding-3-small", "input": ["첫째", "둘째"]}
    assert vectors[0][0] == 0.0 and vectors[1][0] == 1.0
    assert all(len(v) == EMBEDDING_DIMENSIONS for v in vectors)


def test_gms_embedder_rejects_wrong_dimension() -> None:
    def handler(request: httpx.Request) -> httpx.Response:
        return httpx.Response(200, json={"data": [{"index": 0, "embedding": [0.1] * 8}]})

    with pytest.raises(EmbeddingError) as exc:
        _embedder_with(handler).embed(["짧은 벡터"])
    assert exc.value.status_code == 503
    assert "차원" in exc.value.message


def test_gms_embedder_reports_http_error_without_leaking_key() -> None:
    def handler(request: httpx.Request) -> httpx.Response:
        return httpx.Response(500, text="boom")

    with pytest.raises(EmbeddingError) as exc:
        _embedder_with(handler).embed(["아무 문장"])
    assert "500" in exc.value.message
    assert "test-key" not in exc.value.message


def test_gms_embedder_reports_network_failure() -> None:
    def handler(request: httpx.Request) -> httpx.Response:
        raise httpx.ConnectError("no route")

    with pytest.raises(EmbeddingError):
        _embedder_with(handler).embed(["아무 문장"])


def test_gms_embedder_refuses_blank_text() -> None:
    with pytest.raises(ValueError):
        _embedder_with(lambda request: httpx.Response(200, json={"data": []})).embed(["   "])


def test_embed_or_none_swallows_failure_and_returns_none() -> None:
    assert embed_or_none(FailingEmbedder(), "문장") is None
    assert embed_or_none(None, "문장") is None
    assert len(embed_or_none(FakeEmbedder(), "문장")) == EMBEDDING_DIMENSIONS


# --- 저장: 임베딩 열 ----------------------------------------------------------------


def test_create_event_stores_embedding_and_model_name(db_session: Session) -> None:
    fact = service.create_event(db_session, _message_101()[1], FakeEmbedder())

    version = db_session.get(MemoryEvent, fact.event_id).versions[0]
    assert version.embedding_model == "fake-bigram"
    assert len(version.embedding) == EMBEDDING_DIMENSIONS
    assert math.isclose(sum(x * x for x in version.embedding), 1.0, rel_tol=1e-4)


def test_create_event_without_embedder_leaves_embedding_empty(db_session: Session) -> None:
    fact = service.create_event(db_session, _message_101()[1])

    version = db_session.get(MemoryEvent, fact.event_id).versions[0]
    assert version.embedding is None
    assert version.embedding_model is None


def test_embedding_failure_still_saves_the_memory(db_session: Session) -> None:
    fact = service.create_event(db_session, _message_101()[1], FailingEmbedder())

    version = db_session.get(MemoryEvent, fact.event_id).versions[0]
    assert version.content == "매운 음식을 잘 못 먹음"
    assert version.embedding is None and version.embedding_model is None


# --- 검색 -------------------------------------------------------------------------------


def test_search_returns_related_preference_first(db_session: Session) -> None:
    _save_message_101(db_session, FakeEmbedder())

    hits = service.search_events(db_session, FakeEmbedder(), USER_A, CHAR_1, "매운 음식 먹어도 될까")

    assert [hit.fact.content for hit in hits][0] == "매운 음식을 잘 못 먹음"
    assert len(hits) == 3  # 하한은 아직 없다. 전부 거리순으로 온다.
    distances = [hit.distance for hit in hits]
    assert distances == sorted(distances)
    assert 0.0 <= distances[0] < distances[-1] <= 2.0


def test_search_is_isolated_by_user_and_character(db_session: Session) -> None:
    _save_message_101(db_session, FakeEmbedder())
    _save_message_101(db_session, FakeEmbedder(), user_id=USER_B, character_id=CHAR_1)
    _save_message_101(db_session, FakeEmbedder(), user_id=USER_A, character_id=CHAR_2)

    hits = service.search_events(db_session, FakeEmbedder(), USER_A, CHAR_1, "매운 음식")

    assert len(hits) == 3
    assert all(db_session.get(MemoryEvent, hit.fact.event_id).user_id == USER_A for hit in hits)
    assert all(db_session.get(MemoryEvent, hit.fact.event_id).character_id == CHAR_1 for hit in hits)


def test_deleted_event_is_excluded_and_its_embeddings_are_cleared(db_session: Session) -> None:
    ids = _save_message_101(db_session, FakeEmbedder())
    spicy_id = ids[1]

    service.delete_event(db_session, spicy_id, USER_A, CHAR_1, source_message_id=130)
    hits = service.search_events(db_session, FakeEmbedder(), USER_A, CHAR_1, "매운 음식")

    assert spicy_id not in [hit.fact.event_id for hit in hits]
    for version in db_session.get(MemoryEvent, spicy_id).versions:
        assert version.embedding is None and version.embedding_model is None


def test_superseded_version_is_excluded_and_new_content_is_embedded(db_session: Session) -> None:
    ids = _save_message_101(db_session, FakeEmbedder())
    rose_id = ids[2]
    change = MemoryEventChange(
        user_id=USER_A,
        character_id=CHAR_1,
        action="correct",
        source_message_id=125,
        content="순한 로제 떡볶이와 크림 파스타를 좋아함",
    )

    result = service.apply_change(db_session, rose_id, change, FakeEmbedder())
    hits = service.search_events(db_session, FakeEmbedder(), USER_A, CHAR_1, "크림 파스타 먹을까")

    assert result.outcome == "applied"
    assert [hit.fact.event_id for hit in hits].count(rose_id) == 1  # 사건당 한 자리(과거 버전 제외)
    top = hits[0]
    assert top.fact.event_id == rose_id and top.fact.version == 2
    assert top.fact.content == "순한 로제 떡볶이와 크림 파스타를 좋아함"


def test_cancelled_schedule_inherits_embedding_and_stays_searchable_with_state(db_session: Session) -> None:
    ids = _save_message_101(db_session, FakeEmbedder())
    interview_id = ids[0]
    cancel = MemoryEventChange(user_id=USER_A, character_id=CHAR_1, action="cancel", source_message_id=130)

    service.apply_change(db_session, interview_id, cancel, FailingEmbedder())  # content가 없으니 임베딩을 부르지 않는다
    versions = db_session.get(MemoryEvent, interview_id).versions
    hits = service.search_events(db_session, FakeEmbedder(), USER_A, CHAR_1, "피치회사 면접 어떻게 됐어")

    assert versions[1].embedding_model == "fake-bigram"
    assert versions[1].embedding == versions[0].embedding
    assert hits[0].fact.event_id == interview_id
    assert hits[0].fact.event_state == "cancelled"


def test_rows_without_embedding_are_skipped(db_session: Session) -> None:
    service.create_event(db_session, _message_101()[1])  # 벡터 없음
    service.create_event(db_session, _message_101()[2], FakeEmbedder())

    hits = service.search_events(db_session, FakeEmbedder(), USER_A, CHAR_1, "매운 음식")

    assert [hit.fact.content for hit in hits] == ["순한 로제 떡볶이는 좋아함"]


def test_max_distance_drops_far_memories(db_session: Session) -> None:
    _save_message_101(db_session, FakeEmbedder())
    all_hits = service.search_events(db_session, FakeEmbedder(), USER_A, CHAR_1, "매운 음식 먹어도 될까")
    nearest = all_hits[0].distance

    kept = service.search_events(
        db_session, FakeEmbedder(), USER_A, CHAR_1, "매운 음식 먹어도 될까", max_distance=nearest + 1e-6
    )
    none = service.search_events(db_session, FakeEmbedder(), USER_A, CHAR_1, "매운 음식 먹어도 될까", max_distance=0.0)

    assert len(all_hits) == 3
    assert [hit.fact.content for hit in kept] == ["매운 음식을 잘 못 먹음"]
    assert none == []


def test_search_without_embedder_is_503(db_session: Session) -> None:
    with pytest.raises(EmbeddingError) as exc:
        service.search_events(db_session, None, USER_A, CHAR_1, "매운 음식")
    assert exc.value.status_code == 503


def test_search_rejects_wrong_vector_length(db_session: Session) -> None:
    with pytest.raises(AppError) as exc:
        service.search_similar(db_session, USER_A, CHAR_1, [0.0] * 8)
    assert exc.value.code == "MEMORY_EMBEDDING_DIMENSION"
