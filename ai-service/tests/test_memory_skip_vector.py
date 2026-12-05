"""읽기만 하는 기억 조회가 벡터 열을 가져오지 않는지 본다 (S15P31C109-392). 실제 개발 DB를 쓰고 끝나면 되돌린다.

벡터는 1건당 숫자 1,536개라 같이 읽으면 조회가 건수에 비례해 느려진다(-384). 조회 결과는 그대로여야 하고,
벡터를 실제로 쓰는 곳(취소·완료 때 벡터 이어 쓰기)은 같은 세션에서 조회 뒤에도 동작해야 한다.
"""

from __future__ import annotations

from datetime import date

from sqlalchemy import event, select
from sqlalchemy.orm import Session

from app.memory import context, service
from app.memory.models import MemoryVersion
from app.memory.schemas import MemoryEventChange, MemoryEventCreate
from tests.test_memory_embedding import FakeEmbedder

USER, CHARACTER = 990_021, 990_121
PLAIN_VECTOR_COLUMN = "ai.memory_versions.embedding"


def _create(session: Session, content: str, message_id: int, kind: str = "fact", **extra) -> int:
    request = MemoryEventCreate(
        user_id=USER, character_id=CHARACTER, source_message_id=message_id, kind=kind, event_key=kind, content=content, **extra
    )
    return service.create_event(session, request, FakeEmbedder()).event_id


def _selected_columns(session: Session, run) -> list[list[str]]:
    """run()이 보낸 SELECT마다 가져오는 열 목록(SELECT와 FROM 사이)을 돌려준다."""
    statements: list[str] = []

    def record(conn, cursor, statement, parameters, context_, executemany):
        if statement.lstrip().upper().startswith("SELECT"):
            statements.append(statement)

    connection = session.connection()
    event.listen(connection, "before_cursor_execute", record)
    try:
        run()
    finally:
        event.remove(connection, "before_cursor_execute", record)
    return [[part.strip() for part in " ".join(s.split()).split(" FROM ")[0][len("SELECT "):].split(", ")] for s in statements]


def test_load_candidates_does_not_fetch_vector_column(db_session: Session):
    for i, content in enumerate(["매운 음식을 잘 못 먹음", "판교에서 근무함", "고양이 두 마리를 키움"]):
        _create(db_session, content, 101 + i)
    db_session.expire_all()

    loaded: list = []
    columns = _selected_columns(db_session, lambda: loaded.extend(context.load_candidates(db_session, USER, CHARACTER, date(2026, 10, 17))))

    assert [c.fact.content for c in loaded] == ["매운 음식을 잘 못 먹음", "판교에서 근무함", "고양이 두 마리를 키움"]
    assert len(columns) == 1
    assert PLAIN_VECTOR_COLUMN not in columns[0]
    assert "ai.memory_versions.content" in columns[0]  # 다른 열은 그대로 읽는다


def test_search_similar_uses_vector_for_distance_but_does_not_fetch_it(db_session: Session):
    _create(db_session, "매운 음식을 잘 못 먹음", 101)
    _create(db_session, "판교에서 근무함", 102)
    db_session.expire_all()
    query_vector = FakeEmbedder().embed(["매운 음식 먹을까"])[0]

    hits: list = []
    columns = _selected_columns(db_session, lambda: hits.extend(service.search_similar(db_session, USER, CHARACTER, query_vector)))

    assert [hit.fact.content for hit in hits] == ["매운 음식을 잘 못 먹음", "판교에서 근무함"]  # 가까운 순서는 그대로
    assert hits[0].distance < hits[1].distance
    assert PLAIN_VECTOR_COLUMN not in columns[0]
    assert any("<=>" in column and column.endswith("AS distance") for column in columns[0])  # 거리는 DB가 계산해 준다


def test_list_active_events_does_not_fetch_vector_column(db_session: Session):
    _create(db_session, "매운 음식을 잘 못 먹음", 101)
    db_session.expire_all()

    facts: list = []
    columns = _selected_columns(db_session, lambda: facts.extend(service.list_active_events(db_session, USER, CHARACTER).facts))

    assert [fact.content for fact in facts] == ["매운 음식을 잘 못 먹음"]
    assert PLAIN_VECTOR_COLUMN not in columns[0]


def test_vector_is_still_carried_over_when_changed_after_a_lookup_in_same_session(db_session: Session):
    """조회로 벡터 없이 읽어 둔 행을 같은 세션에서 취소해도, 새 버전이 원래 벡터를 이어받는다(추출 워커의 순서)."""
    event_id = _create(db_session, "10월 19일 오후 2시 피치회사 면접", 101, kind="schedule", event_date=date(2026, 10, 19))
    original = list(db_session.scalars(select(MemoryVersion.embedding).where(MemoryVersion.event_id == event_id)).one())
    db_session.expire_all()

    service.list_active_events(db_session, USER, CHARACTER)  # 벡터를 뺀 채로 같은 행을 세션에 올려 둔다
    context.load_candidates(db_session, USER, CHARACTER, date(2026, 10, 17))
    service.apply_change(
        db_session, event_id, MemoryEventChange(user_id=USER, character_id=CHARACTER, action="cancel", source_message_id=102)
    )

    db_session.expire_all()
    current = db_session.scalars(
        select(MemoryVersion).where(MemoryVersion.event_id == event_id, MemoryVersion.version_status == "current")
    ).one()
    assert current.event_state == "cancelled"
    assert current.embedding is not None and list(current.embedding) == original
    assert current.embedding_model == "fake-bigram"
