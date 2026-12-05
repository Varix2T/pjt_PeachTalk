"""선제발화용 기억 확인 테스트 (S15P31C109-81). 실제 개발 DB를 쓰고 끝나면 되돌린다.

기준 시각 2026-10-17 19:00 KST(시간 창 10-16 ~ 10-24). 일정 조회(기간·상태·순서), 최신성(정정·취소·삭제·남의 것),
발화 직전 확인(ready·stale·hold·unavailable)과 HTTP 주소 두 개를 본다.
"""

from collections.abc import Iterator
from datetime import date, datetime, time, timedelta, timezone

import pytest
from fastapi.testclient import TestClient
from sqlalchemy import create_engine
from sqlalchemy.orm import Session

from app.core.db import get_session
from app.core.errors import AppError
from app.memory import jobs, proactive, service
from app.memory.schemas import ExtractionInput, MemoryEventChange, MemoryEventCreate, SourceMessage
from main import app

KST = timezone(timedelta(hours=9))
NOW = datetime(2026, 10, 17, 19, 0, tzinfo=KST)
TODAY = date(2026, 10, 17)
USER_A = 990_001
USER_B = 990_002
CHAR_1 = 990_101
CHAR_2 = 990_102


def _create(session: Session, content: str, kind: str = "fact", message_id: int = 101, user_id: int = USER_A, character_id: int = CHAR_1, **extra):
    request = MemoryEventCreate(
        user_id=user_id, character_id=character_id, source_message_id=message_id, kind=kind, event_key=kind, content=content, **extra
    )
    return service.create_event(session, request)


def _schedule(session: Session, content: str, day: date, at: time | None = None, message_id: int = 101, **owner):
    return _create(session, content, "schedule", message_id, event_date=day, event_time=at, **owner)


def _queued_job(session: Session, message_id: int, user_id: int = USER_A) -> None:
    given = ExtractionInput(user_id=user_id, character_id=CHAR_1, message=SourceMessage(message_id=message_id, text="면접 있어", at=NOW))
    job = jobs.register_job(session, given)
    assert jobs.mark_queued(session, job.id)


@pytest.fixture
def client(db_session: Session) -> Iterator[TestClient]:
    app.dependency_overrides[get_session] = lambda: db_session
    try:
        yield TestClient(app)
    finally:
        app.dependency_overrides.pop(get_session, None)


# --- 일정 조회 -----------------------------------------------------------------------------


def test_list_schedules_filters_range_state_owner_and_orders(db_session: Session) -> None:
    _schedule(db_session, "10월 18일 오후 2시 면접", date(2026, 10, 18), time(14, 0), message_id=111)
    _schedule(db_session, "10월 18일 치과", date(2026, 10, 18), message_id=112)  # 같은 날, 시각 없음 → 먼저
    _schedule(db_session, "10월 23일 부산 여행", date(2026, 10, 23), message_id=113)
    _schedule(db_session, "10월 30일 콘서트", date(2026, 10, 30), message_id=114)  # 기본 기간(+7일) 밖
    _schedule(db_session, "10월 10일 발표", date(2026, 10, 10), message_id=115)  # 과거
    cancelled = _schedule(db_session, "10월 19일 스터디", date(2026, 10, 19), time(15, 0), message_id=116)
    service.apply_change(db_session, cancelled.event_id, MemoryEventChange(user_id=USER_A, character_id=CHAR_1, action="cancel", source_message_id=117))
    _schedule(db_session, "10월 20일 남의 일정", date(2026, 10, 20), message_id=118, user_id=USER_B)
    _schedule(db_session, "10월 20일 다른 캐릭터 일정", date(2026, 10, 20), message_id=119, character_id=CHAR_2)
    _create(db_session, "고양이를 키움", message_id=120)

    result = proactive.list_schedules(db_session, USER_A, CHAR_1, now=NOW)

    assert (result.from_date, result.to_date) == (TODAY, date(2026, 10, 24))
    assert [f.content for f in result.facts] == ["10월 18일 치과", "10월 18일 오후 2시 면접", "10월 23일 부산 여행"]
    assert all(f.event_state == "scheduled" and f.version_id > 0 for f in result.facts)


def test_list_schedules_explicit_range_and_bad_range(db_session: Session) -> None:
    _schedule(db_session, "10월 30일 콘서트", date(2026, 10, 30), message_id=114)

    wide = proactive.list_schedules(db_session, USER_A, CHAR_1, from_date=date(2026, 10, 25), to_date=date(2026, 11, 5))
    assert [f.content for f in wide.facts] == ["10월 30일 콘서트"]
    assert proactive.list_schedules(db_session, USER_A, CHAR_1, from_date=date(2026, 11, 1), to_date=date(2026, 11, 5)).facts == []

    with pytest.raises(AppError) as exc:
        proactive.list_schedules(db_session, USER_A, CHAR_1, from_date=date(2026, 10, 20), to_date=date(2026, 10, 19))
    assert exc.value.status_code == 422


# --- 최신성 -------------------------------------------------------------------------------------


def test_version_fresh_follows_correct_cancel_delete_and_owner(db_session: Session) -> None:
    created = _schedule(db_session, "10월 19일 오후 2시 면접", date(2026, 10, 19), time(14, 0), message_id=101)
    assert proactive.version_is_fresh(db_session, created.version_id, USER_A, CHAR_1) is True
    assert proactive.version_is_fresh(db_session, created.version_id, USER_B, CHAR_1) is False  # 남의 범위
    assert proactive.version_is_fresh(db_session, 999_999_999, USER_A, CHAR_1) is False

    corrected = service.apply_change(db_session, created.event_id, MemoryEventChange(
        user_id=USER_A, character_id=CHAR_1, action="correct", content="10월 21일 오후 2시 면접",
        changed_fields=["event_date"], event_date=date(2026, 10, 21), source_message_id=125,
    ))
    assert proactive.version_is_fresh(db_session, created.version_id, USER_A, CHAR_1) is False  # 정정 전 버전
    assert proactive.version_is_fresh(db_session, corrected.fact.version_id, USER_A, CHAR_1) is True

    cancelled = service.apply_change(db_session, created.event_id, MemoryEventChange(user_id=USER_A, character_id=CHAR_1, action="cancel", source_message_id=130))
    assert proactive.version_is_fresh(db_session, cancelled.fact.version_id, USER_A, CHAR_1) is False  # 취소

    other = _schedule(db_session, "10월 22일 치과", date(2026, 10, 22), message_id=140)
    service.delete_event(db_session, other.event_id, USER_A, CHAR_1, 141)
    assert proactive.version_is_fresh(db_session, other.version_id, USER_A, CHAR_1) is False  # 삭제


# --- 발화 직전 확인 -----------------------------------------------------------------------


def test_check_is_ready_with_window_schedules_only(db_session: Session) -> None:
    tomorrow = _schedule(db_session, "10월 18일 오후 2시 면접", date(2026, 10, 18), time(14, 0), message_id=111)
    _schedule(db_session, "10월 30일 콘서트", date(2026, 10, 30), message_id=114)  # 창 밖
    _create(db_session, "고양이를 키움", message_id=120)  # 일정 아님

    result = proactive.check_proactive(db_session, USER_A, CHAR_1, version_id=tomorrow.version_id, now=NOW)

    assert result.status == "ready" and result.reason is None
    assert [f.event_id for f in result.facts] == [tomorrow.event_id]
    assert (result.unfinished_jobs, result.pending_review, result.version_fresh) == (False, False, True)
    assert result.checked_at == NOW


def test_check_without_memory_is_ready_with_empty_facts(db_session: Session) -> None:
    result = proactive.check_proactive(db_session, USER_A, CHAR_1, now=NOW)
    assert result.status == "ready" and result.facts == [] and result.version_fresh is None


def test_check_holds_while_jobs_unfinished_then_ready(db_session: Session) -> None:
    _schedule(db_session, "10월 18일 면접", date(2026, 10, 18), message_id=111)
    _queued_job(db_session, 125)

    held = proactive.check_proactive(db_session, USER_A, CHAR_1, now=NOW)
    assert held.status == "hold" and held.unfinished_jobs is True and held.facts == []
    assert held.reason and held.reason.startswith("기억 처리 중")

    other_user = proactive.check_proactive(db_session, USER_B, CHAR_1, now=NOW)
    assert other_user.status == "ready"  # 다른 사용자의 작업은 영향 없음


def test_check_holds_on_pending_review(db_session: Session) -> None:
    created = _schedule(db_session, "10월 18일 면접", date(2026, 10, 18), message_id=111)
    service.apply_change(db_session, created.event_id, MemoryEventChange(
        user_id=USER_A, character_id=CHAR_1, action="cancel", source_message_id=130, needs_review=True, review_reason="취소 대상이 애매함",
    ))

    result = proactive.check_proactive(db_session, USER_A, CHAR_1, version_id=created.version_id, now=NOW)
    assert result.status == "hold" and result.pending_review is True and result.version_fresh is True


def test_check_stale_wins_over_hold(db_session: Session) -> None:
    created = _schedule(db_session, "10월 19일 면접", date(2026, 10, 19), message_id=101)
    service.apply_change(db_session, created.event_id, MemoryEventChange(user_id=USER_A, character_id=CHAR_1, action="cancel", source_message_id=130))
    _queued_job(db_session, 131)

    result = proactive.check_proactive(db_session, USER_A, CHAR_1, version_id=created.version_id, now=NOW)
    assert result.status == "stale" and result.version_fresh is False and result.unfinished_jobs is True and result.facts == []


def test_check_db_down_is_unavailable() -> None:
    engine = create_engine("postgresql+psycopg://x:x@127.0.0.1:1/x", connect_args={"connect_timeout": 3})
    with Session(engine) as session:
        result = proactive.check_proactive(session, USER_A, CHAR_1, now=NOW)
    assert result.status == "unavailable" and "DB" in (result.reason or "") and result.facts == []


# --- HTTP --------------------------------------------------------------------------------------


def test_schedules_endpoint_shape_and_defaults(client: TestClient, db_session: Session) -> None:
    _schedule(db_session, "면접", date.today() + timedelta(days=2), time(14, 0), message_id=111)

    response = client.get("/memory/schedules", params={"user_id": USER_A, "character_id": CHAR_1})

    assert response.status_code == 200
    body = response.json()
    assert body["user_id"] == USER_A and body["from_date"] <= body["to_date"]
    assert len(body["facts"]) == 1 and body["facts"][0]["event_time"] == "14:00" and body["facts"][0]["event_state"] == "scheduled"


def test_schedules_endpoint_bad_range_is_422_common_format(client: TestClient) -> None:
    response = client.get("/memory/schedules", params={"user_id": USER_A, "character_id": CHAR_1, "from": "2026-10-20", "to": "2026-10-19"})
    assert response.status_code == 422
    assert set(response.json()) >= {"code", "message"}


def test_proactive_check_endpoint(client: TestClient, db_session: Session) -> None:
    created = _schedule(db_session, "면접", date.today() + timedelta(days=1), message_id=111)

    ready = client.get("/memory/proactive-check", params={"user_id": USER_A, "character_id": CHAR_1, "version_id": created.version_id})
    assert ready.status_code == 200 and ready.json()["status"] == "ready" and ready.json()["version_fresh"] is True

    _queued_job(db_session, 125)
    held = client.get("/memory/proactive-check", params={"user_id": USER_A, "character_id": CHAR_1})
    assert held.status_code == 200 and held.json()["status"] == "hold" and held.json()["facts"] == []
