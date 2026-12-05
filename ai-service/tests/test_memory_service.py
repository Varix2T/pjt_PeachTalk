"""기억 저장·조회·변경 로직 테스트 (S15P31C109-77, -146에서 v3 열로 맞춤, -78 정정·취소·완료, -147 삭제, -148 재적용·롤백·보류 추가). 실제 개발 DB를 쓰고, 끝나면 되돌린다.

면접 예시: 사용자 A가 캐릭터와 대화하며 메시지 101에서 일정 1개·취향 2개를 말한다.
"""

import threading
from datetime import date, datetime, time, timezone

import pytest
from sqlalchemy import create_engine, delete, select
from sqlalchemy.exc import OperationalError
from sqlalchemy.orm import Session

from app.core.config import get_settings
from app.core.errors import AppError
from app.memory import service
from app.memory.models import MemoryEvent, MemoryVersion
from app.memory.schemas import EvidenceItem, MemoryEventChange, MemoryEventCreate

# 개발 DB에 다른 데이터가 있어도 섞이지 않도록 쓰지 않을 만한 큰 ID를 쓴다.
USER_A = 990_001
USER_B = 990_002
CHAR_1 = 990_101
CHAR_2 = 990_102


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
            evidence=[EvidenceItem(role="user", quote="10월 19일 오후 2시에 피치회사 면접이 있어")],
        ),
        MemoryEventCreate(**common, kind="preference", event_key="food:매운음식", content="매운 음식을 잘 못 먹음"),
        MemoryEventCreate(
            **common, kind="preference", event_key="food:순한로제떡볶이", content="순한 로제 떡볶이는 좋아함"
        ),
    ]


def _save_message_101(session: Session, **owner) -> list[int]:
    return [service.create_event(session, request).event_id for request in _message_101(**owner)]


# --- 저장 -----------------------------------------------------------------------


def test_create_event_saves_first_current_version(db_session: Session) -> None:
    fact = service.create_event(db_session, _message_101()[0])

    assert fact.version == 1
    assert fact.kind == "schedule"
    assert fact.event_state == "scheduled"
    assert fact.source_message_id == 101
    assert fact.pending_review is False

    event = db_session.get(MemoryEvent, fact.event_id)
    assert event.last_source_message_id == 101
    assert event.deleted_at is None
    assert event.pending_review is False
    assert [(v.version, v.version_status, v.event_state) for v in event.versions] == [(1, "current", "scheduled")]
    assert event.versions[0].evidence == [{"role": "user", "quote": "10월 19일 오후 2시에 피치회사 면접이 있어"}]


def test_event_date_and_time_come_back_unchanged_after_db_round_trip(db_session: Session) -> None:
    service.create_event(db_session, _message_101()[0])

    fact = service.list_active_events(db_session, USER_A, CHAR_1).facts[0]

    # 벽시계 값이라 시간대 변환이 없다. 넣은 그대로 나와야 한다.
    assert fact.event_date == date(2026, 10, 19)
    assert fact.event_time == time(14, 0)


def test_app_timezone_setting_does_not_change_event_date_time(
    db_session: Session, monkeypatch: pytest.MonkeyPatch
) -> None:
    service.create_event(db_session, _message_101()[0])
    monkeypatch.setattr(get_settings(), "app_timezone", "UTC")

    fact = service.list_active_events(db_session, USER_A, CHAR_1).facts[0]

    # v2의 event_at은 시간대에 따라 05:00Z로 바뀌었지만, 벽시계 값은 설정과 무관하다.
    assert fact.event_date == date(2026, 10, 19)
    assert fact.event_time == time(14, 0)


def test_schedule_without_time_keeps_event_time_none(db_session: Session) -> None:
    request = MemoryEventCreate(
        user_id=USER_A,
        character_id=CHAR_1,
        source_message_id=102,
        kind="schedule",
        event_key="trip:부산",
        content="10월 25일 부산 여행",
        event_date=date(2026, 10, 25),
    )

    fact = service.create_event(db_session, request)

    assert fact.event_date == date(2026, 10, 25)
    assert fact.event_time is None  # 임의 시각으로 채우지 않는다
    assert fact.event_state == "scheduled"


def test_non_schedule_has_no_event_state(db_session: Session) -> None:
    fact = service.create_event(db_session, _message_101()[1])

    assert fact.event_date is None
    assert fact.event_time is None
    assert fact.event_state is None


def test_episode_kind_is_accepted(db_session: Session) -> None:
    request = MemoryEventCreate(
        user_id=USER_A,
        character_id=CHAR_1,
        source_message_id=152,
        kind="episode",
        event_key="nickname:전자레인지",
        content="사용자가 면접 긴장을 데워 주겠다는 농담 뒤 캐릭터를 전자레인지라고 부르기로 함",
        evidence=[
            EvidenceItem(role="assistant", quote="전자레인지가 돼서 데워 줄게"),
            EvidenceItem(role="user", quote="그럼 넌 이제 전자레인지야"),
        ],
    )

    fact = service.create_event(db_session, request)

    assert fact.kind == "episode"
    assert fact.event_state is None


# --- 활성 조회 --------------------------------------------------------------------


def test_message_101_gives_three_active_memories(db_session: Session) -> None:
    _save_message_101(db_session)

    result = service.list_active_events(db_session, USER_A, CHAR_1)

    assert [f.kind for f in result.facts] == ["schedule", "preference", "preference"]
    assert [f.content for f in result.facts][1:] == ["매운 음식을 잘 못 먹음", "순한 로제 떡볶이는 좋아함"]


def test_other_user_or_character_sees_nothing(db_session: Session) -> None:
    _save_message_101(db_session)

    assert service.list_active_events(db_session, USER_B, CHAR_1).facts == []
    assert service.list_active_events(db_session, USER_A, CHAR_2).facts == []


def test_deleted_event_and_superseded_versions_are_excluded(db_session: Session) -> None:
    interview_id, spicy_id, rose_id = _save_message_101(db_session)
    # 정정·삭제 로직은 -78·-147에서 만든다. 여기서는 DB 상태를 직접 바꿔 조회 조건만 확인한다.
    db_session.get(MemoryEvent, spicy_id).deleted_at = datetime.now(timezone.utc)
    db_session.get(MemoryEvent, interview_id).versions[0].version_status = "superseded"
    db_session.flush()

    result = service.list_active_events(db_session, USER_A, CHAR_1)

    assert [f.event_id for f in result.facts] == [rose_id]


def test_cancelled_schedule_stays_active_with_its_state(db_session: Session) -> None:
    interview_id = _save_message_101(db_session)[0]
    # 취소는 삭제가 아니다. current 버전의 event_state만 cancelled가 된다(-78에서 새 버전으로 구현).
    db_session.get(MemoryEvent, interview_id).versions[0].event_state = "cancelled"
    db_session.flush()

    result = service.list_active_events(db_session, USER_A, CHAR_1)

    interview = next(f for f in result.facts if f.event_id == interview_id)
    assert interview.event_state == "cancelled"
    assert interview.event_date == date(2026, 10, 19)  # 회상용으로 날짜는 남는다


def test_pending_review_flag_is_passed_through(db_session: Session) -> None:
    interview_id = _save_message_101(db_session)[0]
    db_session.get(MemoryEvent, interview_id).pending_review = True
    db_session.flush()

    result = service.list_active_events(db_session, USER_A, CHAR_1)

    assert [f.pending_review for f in result.facts] == [True, False, False]


# --- 이력 조회 --------------------------------------------------------------------


def test_history_lists_versions_in_order(db_session: Session) -> None:
    interview_id = _save_message_101(db_session)[0]
    # 정정 로직(-78) 전이므로 v2를 직접 넣어 정렬만 확인한다.
    event = db_session.get(MemoryEvent, interview_id)
    event.versions[0].version_status = "superseded"
    db_session.flush()
    db_session.add(
        MemoryVersion(
            event_id=interview_id,
            version=2,
            content="10월 21일 오후 2시 피치회사 면접",
            event_date=date(2026, 10, 21),
            event_time=time(14, 0),  # "시간은 그대로" 승계
            version_status="current",
            event_state="scheduled",
            source_message_id=125,
        )
    )
    db_session.flush()
    db_session.expire(event)

    history = service.get_event_history(db_session, interview_id, USER_A, CHAR_1)

    assert history.event_key == "interview:피치회사"
    assert history.pending_review is False
    assert [(v.version, v.version_status, v.event_state, v.event_date, v.source_message_id) for v in history.versions] == [
        (1, "superseded", "scheduled", date(2026, 10, 19), 101),
        (2, "current", "scheduled", date(2026, 10, 21), 125),
    ]
    assert history.versions[0].evidence == [
        EvidenceItem(role="user", quote="10월 19일 오후 2시에 피치회사 면접이 있어")
    ]
    assert history.versions[1].evidence is None


@pytest.mark.parametrize(
    "case",
    ["other_user", "other_character", "deleted", "missing"],
)
def test_history_hides_events_that_are_not_yours(db_session: Session, case: str) -> None:
    interview_id = _save_message_101(db_session)[0]
    user_id, character_id, event_id = USER_A, CHAR_1, interview_id
    if case == "other_user":
        user_id = USER_B
    elif case == "other_character":
        character_id = CHAR_2
    elif case == "deleted":
        db_session.get(MemoryEvent, interview_id).deleted_at = datetime.now(timezone.utc)
        db_session.flush()
    else:
        event_id = interview_id + 1_000_000

    with pytest.raises(AppError) as exc_info:
        service.get_event_history(db_session, event_id, user_id, character_id)

    assert exc_info.value.code == "MEMORY_EVENT_NOT_FOUND"
    assert exc_info.value.status_code == 404


# --- DB 장애 (실제 DB 불필요) --------------------------------------------------------


def test_db_down_becomes_503_not_500() -> None:
    # 포트 1은 아무도 듣지 않으므로 연결이 바로 거부된다.
    engine = create_engine("postgresql+psycopg://x:x@127.0.0.1:1/x", connect_args={"connect_timeout": 3})
    with Session(engine) as session, pytest.raises(AppError) as exc_info:
        service.list_active_events(session, USER_A, CHAR_1)

    assert exc_info.value.code == "DB_UNAVAILABLE"
    assert exc_info.value.status_code == 503


# --- 정정·취소·완료 (S15P31C109-78) ---------------------------------------------------
# memory-schema.md §7의 -78 조건 다섯 줄을 그대로 옮겼다. 학습 예시: 101(19일 14:00) → 125(21일) → 126(15:00) → 130(취소).


def _change(action: str, source_message_id: int, **fields) -> MemoryEventChange:
    return MemoryEventChange(
        user_id=USER_A, character_id=CHAR_1, action=action, source_message_id=source_message_id, **fields
    )


def _correct_125(content: str = "10월 21일 오후 2시 피치회사 면접") -> MemoryEventChange:
    return _change("correct", 125, content=content, changed_fields=["event_date"], event_date=date(2026, 10, 21))


def test_correct_keeps_time_when_only_date_changes(db_session: Session) -> None:
    """125 '21일로 바뀌었어, 시간은 그대로야' → 21일 14:00. changed_fields 밖의 event_time은 기존 값을 가져온다(A안)."""
    interview_id = _save_message_101(db_session)[0]

    result = service.apply_change(db_session, interview_id, _correct_125())

    assert result.outcome == "applied"
    assert result.fact.version == 2
    assert result.fact.event_date == date(2026, 10, 21)
    assert result.fact.event_time == time(14, 0)
    assert result.fact.event_state == "scheduled"
    assert result.fact.source_message_id == 125

    event = db_session.get(MemoryEvent, interview_id)
    assert event.last_source_message_id == 125
    assert [(v.version, v.version_status) for v in event.versions] == [(1, "superseded"), (2, "current")]
    assert service.list_active_events(db_session, USER_A, CHAR_1).facts[0].version == 2


def test_late_result_from_older_message_is_not_applied(db_session: Session) -> None:
    """§7-1: 125 정정 뒤 101 쪽 결과가 늦게 와도 21일 14:00 유지."""
    interview_id = _save_message_101(db_session)[0]
    service.apply_change(db_session, interview_id, _correct_125())

    late = _change(
        "correct", 101, content="10월 19일 오후 2시 피치회사 면접", changed_fields=["event_date"], event_date=date(2026, 10, 19)
    )
    result = service.apply_change(db_session, interview_id, late)

    assert result.outcome == "stale"
    assert result.fact.version == 2
    assert result.fact.event_date == date(2026, 10, 21)
    assert len(db_session.get(MemoryEvent, interview_id).versions) == 2


def test_cancel_keeps_current_and_rejects_older_messages(db_session: Session) -> None:
    """§7-2: 130 취소 → current는 cancelled. 101·125가 늦게 와도 그대로. 활성 조회에서 예정이 아니다."""
    interview_id = _save_message_101(db_session)[0]
    service.apply_change(db_session, interview_id, _correct_125())

    cancelled = service.apply_change(db_session, interview_id, _change("cancel", 130))
    assert cancelled.outcome == "applied"
    assert cancelled.fact.version == 3
    assert cancelled.fact.event_state == "cancelled"
    assert cancelled.fact.content == "10월 21일 오후 2시 피치회사 면접"  # 회상용으로 내용·시각을 보존한다
    assert cancelled.fact.event_date == date(2026, 10, 21)
    assert cancelled.fact.event_time == time(14, 0)

    assert service.apply_change(db_session, interview_id, _correct_125()).outcome == "stale"
    late_101 = _change(
        "correct", 101, content="10월 19일 오후 2시 피치회사 면접", changed_fields=["event_date"], event_date=date(2026, 10, 19)
    )
    assert service.apply_change(db_session, interview_id, late_101).outcome == "stale"

    facts = service.list_active_events(db_session, USER_A, CHAR_1).facts
    interview = next(f for f in facts if f.event_id == interview_id)
    assert interview.event_state == "cancelled"
    assert [f.event_id for f in facts if f.event_state == "scheduled"] == []


def test_done_marks_schedule_finished_but_keeps_it_for_recall(db_session: Session) -> None:
    """§7-3: '면접 봤어' → current는 done. 예정은 아니고, 회상 조회(활성 목록)에는 상태와 함께 남는다."""
    interview_id = _save_message_101(db_session)[0]

    result = service.apply_change(db_session, interview_id, _change("done", 140))

    assert result.outcome == "applied"
    assert result.fact.event_state == "done"
    assert result.fact.event_date == date(2026, 10, 19)
    facts = service.list_active_events(db_session, USER_A, CHAR_1).facts
    assert next(f for f in facts if f.event_id == interview_id).event_state == "done"


def test_two_corrections_in_a_row_combine_date_and_time(db_session: Session) -> None:
    """§7-4: 125(날짜 21일) → 126(시각 15:00) → 21일 15:00. 126의 목록에 날짜가 없으니 125가 만든 값을 가져온다."""
    interview_id = _save_message_101(db_session)[0]
    service.apply_change(db_session, interview_id, _correct_125())

    result = service.apply_change(
        db_session,
        interview_id,
        _change("correct", 126, content="10월 21일 오후 3시 피치회사 면접", changed_fields=["event_time"], event_time=time(15, 0)),
    )

    assert result.outcome == "applied"
    assert result.fact.version == 3
    assert result.fact.event_date == date(2026, 10, 21)
    assert result.fact.event_time == time(15, 0)


def test_concurrent_correction_waits_for_the_row_lock_and_builds_on_the_new_current() -> None:
    """§7-4의 "둘 다 옛 버전을 읽었어도": 125와 126이 동시에 와도 결과는 21일 15:00.

    두 세션을 따로 연다. 첫 세션이 사건 행을 잠근 채로 있으면 두 번째 세션의 126은 잠금(FOR UPDATE)에 막혀 기다린다.
    첫 세션이 125를 적용하고 commit한 뒤에야 126이 들어가고, 그때는 125가 만든 current를 읽는다.
    savepoint 방식의 db_session으로는 두 연결을 못 만들므로 직접 연결하고, 끝에서 사건을 지운다.
    """
    url = get_settings().database_url
    if not url:
        pytest.skip("DATABASE_URL이 없어 DB 테스트를 건너뜁니다.")
    engine = create_engine(url, connect_args={"connect_timeout": 3})
    try:
        engine.connect().close()
    except OperationalError:
        engine.dispose()
        pytest.skip("DB에 연결할 수 없어 DB 테스트를 건너뜁니다.")

    setup = Session(engine)
    interview_id = service.create_event(
        setup,
        MemoryEventCreate(
            user_id=USER_A,
            character_id=CHAR_1,
            kind="schedule",
            event_key="interview:잠금테스트",
            content="10월 19일 오후 2시 면접",
            event_date=date(2026, 10, 19),
            event_time=time(14, 0),
            source_message_id=101,
        ),
    ).event_id
    setup.close()

    first = Session(engine)
    second = Session(engine)
    second_result: list = []

    def run_second() -> None:
        second_result.append(
            service.apply_change(
                second,
                interview_id,
                _change("correct", 126, content="10월 21일 오후 3시 면접", changed_fields=["event_time"], event_time=time(15, 0)),
            )
        )

    try:
        # 첫 세션이 잠금을 잡는다. (apply_change가 commit 직전에 멈춘 상태를 흉내 낸다.)
        assert first.scalar(select(MemoryEvent).where(MemoryEvent.id == interview_id).with_for_update()) is not None

        worker = threading.Thread(target=run_second)
        worker.start()
        worker.join(timeout=1.0)
        assert worker.is_alive(), "두 번째 세션은 잠금이 풀릴 때까지 기다려야 한다"

        first_result = service.apply_change(first, interview_id, _correct_125("10월 21일 오후 2시 면접"))
        assert first_result.outcome == "applied"  # commit → 잠금 해제
        worker.join(timeout=5.0)
        assert not worker.is_alive()

        assert second_result[0].outcome == "applied"
        assert second_result[0].fact.version == 3
        assert second_result[0].fact.event_date == date(2026, 10, 21)  # 125가 만든 날짜 위에
        assert second_result[0].fact.event_time == time(15, 0)  # 126의 시각
    finally:
        first.close()
        second.close()
        with Session(engine) as cleanup:
            # ORM의 session.delete는 자식 행의 event_id를 NULL로 만들려다 실패한다. SQL DELETE로 지우면 DB의 ondelete CASCADE가 versions도 지운다.
            cleanup.execute(delete(MemoryEvent).where(MemoryEvent.id == interview_id))
            cleanup.commit()
        engine.dispose()


def test_correct_with_date_only_keeps_time_none(db_session: Session) -> None:
    """§7-5: 날짜만 말한 일정은 event_time NULL. 정정도 시각을 지어내지 않는다."""
    trip = service.create_event(
        db_session,
        MemoryEventCreate(
            user_id=USER_A,
            character_id=CHAR_1,
            source_message_id=102,
            kind="schedule",
            event_key="trip:부산",
            content="10월 25일 부산 여행",
            event_date=date(2026, 10, 25),
        ),
    )

    result = service.apply_change(
        db_session,
        trip.event_id,
        _change("correct", 103, content="10월 26일 부산 여행", changed_fields=["event_date"], event_date=date(2026, 10, 26)),
    )

    assert result.fact.event_date == date(2026, 10, 26)
    assert result.fact.event_time is None


def test_correct_can_clear_time_when_listed_in_changed_fields(db_session: Session) -> None:
    """A안이 B안과 다른 지점: "면접 시간이 아직 안 정해졌대" → 목록에 event_time을 넣고 값을 비우면 시각 없음이 된다."""
    interview_id = _save_message_101(db_session)[0]

    result = service.apply_change(
        db_session,
        interview_id,
        _change("correct", 127, content="10월 19일 피치회사 면접, 시각 미정", changed_fields=["event_time"], event_time=None),
    )

    assert result.outcome == "applied"
    assert result.fact.event_date == date(2026, 10, 19)  # 목록 밖이라 그대로
    assert result.fact.event_time is None  # 목록 안, 값 없음 → 지움


def test_same_message_twice_changes_nothing(db_session: Session) -> None:
    """같은 메시지 재처리는 '이미 반영됨'. 버전은 한 번만 는다(-148 멱등 조건 중 이 함수가 맡는 부분)."""
    interview_id = _save_message_101(db_session)[0]
    service.apply_change(db_session, interview_id, _correct_125())

    result = service.apply_change(db_session, interview_id, _correct_125())

    assert result.outcome == "already_applied"
    assert result.fact.version == 2
    assert len(db_session.get(MemoryEvent, interview_id).versions) == 2


def test_change_clears_pending_review(db_session: Session) -> None:
    interview_id = _save_message_101(db_session)[0]
    db_session.get(MemoryEvent, interview_id).pending_review = True
    db_session.flush()

    result = service.apply_change(db_session, interview_id, _correct_125())

    assert result.fact.pending_review is False


def test_cancel_or_done_on_non_schedule_is_rejected(db_session: Session) -> None:
    spicy_id = _save_message_101(db_session)[1]

    with pytest.raises(AppError) as exc:
        service.apply_change(db_session, spicy_id, _change("cancel", 125))

    assert exc.value.code == "MEMORY_CHANGE_NOT_SCHEDULE"
    assert exc.value.status_code == 400
    assert len(db_session.get(MemoryEvent, spicy_id).versions) == 1


def test_correct_with_date_on_non_schedule_is_rejected(db_session: Session) -> None:
    spicy_id = _save_message_101(db_session)[1]

    with pytest.raises(AppError) as exc:
        service.apply_change(
            db_session,
            spicy_id,
            _change("correct", 125, content="매운 음식도 먹음", changed_fields=["event_date"], event_date=date(2026, 10, 21)),
        )

    assert exc.value.code == "MEMORY_CHANGE_DATE_ON_NON_SCHEDULE"


def test_correct_preference_content_only(db_session: Session) -> None:
    spicy_id = _save_message_101(db_session)[1]

    result = service.apply_change(db_session, spicy_id, _change("correct", 125, content="매운 음식도 조금은 먹음"))

    assert result.outcome == "applied"
    assert result.fact.content == "매운 음식도 조금은 먹음"
    assert result.fact.event_state is None


@pytest.mark.parametrize("case", ["other_user", "other_character", "deleted", "missing"])
def test_change_on_event_that_is_not_yours_is_404(db_session: Session, case: str) -> None:
    interview_id = _save_message_101(db_session)[0]
    owner = dict(user_id=USER_A, character_id=CHAR_1)
    if case == "other_user":
        owner["user_id"] = USER_B
    elif case == "other_character":
        owner["character_id"] = CHAR_2
    elif case == "deleted":
        db_session.get(MemoryEvent, interview_id).deleted_at = datetime.now(timezone.utc)
        db_session.flush()
    else:
        interview_id = 999_999_999
    request = MemoryEventChange(**owner, action="cancel", source_message_id=130)

    with pytest.raises(AppError) as exc:
        service.apply_change(db_session, interview_id, request)

    assert exc.value.code == "MEMORY_EVENT_NOT_FOUND"
    assert exc.value.status_code == 404


# --- 사건 단위 삭제 "잊어줘" (S15P31C109-147) --------------------------------------------
# memory-schema.md §7의 -147 조건: 140 삭제 → deleted_at 기록, 모든 버전 내용·근거 비움, 활성 조회에 없음,
# 같은 메시지 재추출로 부활하지 않음 / 삭제된 사건을 가리키는 target_event_id는 거부.


def test_delete_marks_event_and_clears_every_version(db_session: Session) -> None:
    interview_id = _save_message_101(db_session)[0]
    service.apply_change(db_session, interview_id, _correct_125())  # v1 superseded, v2 current

    result = service.delete_event(db_session, interview_id, USER_A, CHAR_1, source_message_id=140)

    assert result.outcome == "deleted"
    assert result.event_id == interview_id
    assert result.versions_cleared == 2
    assert result.deleted_at is not None

    event = db_session.get(MemoryEvent, interview_id)
    assert event.deleted_at is not None
    assert event.last_source_message_id == 140
    # 행은 남고(뼈대), 내용·근거만 비운다. 상태·날짜 열은 그대로라 "무엇이었는지"는 안 보이고 "있었다"만 남는다.
    assert [(v.version, v.content, v.evidence) for v in event.versions] == [(1, "", None), (2, "", None)]
    assert [v.version_status for v in event.versions] == ["superseded", "current"]


def test_deleted_event_disappears_from_active_list_and_history(db_session: Session) -> None:
    interview_id, spicy_id, rose_id = _save_message_101(db_session)

    service.delete_event(db_session, interview_id, USER_A, CHAR_1, source_message_id=140)

    facts = service.list_active_events(db_session, USER_A, CHAR_1).facts
    assert [f.event_id for f in facts] == [spicy_id, rose_id]  # 다른 사건은 멀쩡하다
    with pytest.raises(AppError) as exc:
        service.get_event_history(db_session, interview_id, USER_A, CHAR_1)
    assert exc.value.code == "MEMORY_EVENT_NOT_FOUND"


def test_deleted_event_does_not_come_back_through_change_or_second_delete(db_session: Session) -> None:
    """§7: 삭제된 사건을 가리키는 대상은 거부(404). 125 정정이 늦게 와도, 140을 다시 처리해도 내용은 비어 있는 그대로."""
    interview_id = _save_message_101(db_session)[0]
    service.delete_event(db_session, interview_id, USER_A, CHAR_1, source_message_id=140)

    for request in (_correct_125(), _change("cancel", 141), _change("correct", 145, content="x")):
        with pytest.raises(AppError) as exc:
            service.apply_change(db_session, interview_id, request)
        assert exc.value.code == "MEMORY_EVENT_NOT_FOUND"
    with pytest.raises(AppError) as exc:
        service.delete_event(db_session, interview_id, USER_A, CHAR_1, source_message_id=140)
    assert exc.value.code == "MEMORY_EVENT_NOT_FOUND"

    event = db_session.get(MemoryEvent, interview_id)
    assert [v.content for v in event.versions] == [""]
    assert len(event.versions) == 1


def test_delete_older_than_last_applied_message_is_stale(db_session: Session) -> None:
    """140 '잊어줘'보다 나중인 145 정정이 먼저 반영됐으면 지우지 않는다. 나중에 다시 말한 것은 새 동의다(전략 §5.5)."""
    interview_id = _save_message_101(db_session)[0]
    service.apply_change(
        db_session, interview_id, _change("correct", 145, content="10월 21일 면접", changed_fields=["event_date"], event_date=date(2026, 10, 21))
    )

    result = service.delete_event(db_session, interview_id, USER_A, CHAR_1, source_message_id=140)

    assert result.outcome == "stale"
    assert result.versions_cleared == 0
    assert result.deleted_at is None
    event = db_session.get(MemoryEvent, interview_id)
    assert event.deleted_at is None
    assert event.last_source_message_id == 145
    assert event.versions[-1].content == "10월 21일 면접"


def test_delete_clears_pending_review(db_session: Session) -> None:
    interview_id = _save_message_101(db_session)[0]
    db_session.get(MemoryEvent, interview_id).pending_review = True
    db_session.flush()

    service.delete_event(db_session, interview_id, USER_A, CHAR_1, source_message_id=140)

    assert db_session.get(MemoryEvent, interview_id).pending_review is False


@pytest.mark.parametrize("case", ["other_user", "other_character", "missing"])
def test_delete_on_event_that_is_not_yours_is_404_and_touches_nothing(db_session: Session, case: str) -> None:
    interview_id = _save_message_101(db_session)[0]
    owner = dict(user_id=USER_A, character_id=CHAR_1)
    if case == "other_user":
        owner["user_id"] = USER_B
    elif case == "other_character":
        owner["character_id"] = CHAR_2
    target = 999_999_999 if case == "missing" else interview_id

    with pytest.raises(AppError) as exc:
        service.delete_event(db_session, target, source_message_id=140, **owner)

    assert exc.value.code == "MEMORY_EVENT_NOT_FOUND"
    assert exc.value.status_code == 404
    event = db_session.get(MemoryEvent, interview_id)
    assert event.deleted_at is None
    assert event.versions[0].content == "10월 19일 오후 2시 피치회사 면접"


# --- 재적용 무변경·롤백 복구·보류 (S15P31C109-148) ------------------------------------------
# memory-schema.md §7의 -148 조건: 125를 두 번 처리해도 버전은 한 번만 증가 / 중간 저장 실패 시 기존 current 복구 /
# 보류(needs_review) 반환 형식과 pending_review 표시·해제.


def test_same_message_without_a_matching_version_is_409_not_a_silent_success(db_session: Session) -> None:
    """마지막 반영 메시지가 125로 적혀 있는데 125로 만든 버전이 없으면 근거를 확인할 수 없다. 임의로 성공하지 않는다."""
    interview_id = _save_message_101(db_session)[0]
    db_session.get(MemoryEvent, interview_id).last_source_message_id = 125
    db_session.flush()

    with pytest.raises(AppError) as exc:
        service.apply_change(db_session, interview_id, _correct_125())

    assert exc.value.code == "MEMORY_CHANGE_CONFLICT"
    assert exc.value.status_code == 409
    event = db_session.get(MemoryEvent, interview_id)
    assert [(v.version, v.version_status) for v in event.versions] == [(1, "current")]


def test_insert_failure_rolls_back_and_keeps_the_old_current(db_session: Session) -> None:
    """§7: 중간 저장 실패 시 기존 current 복구.

    (사건, 메시지) 유일 제약에 걸리도록 125번 버전을 미리 심어 두고 125 정정을 보낸다.
    superseded UPDATE가 먼저 나간 뒤 INSERT가 실패하므로, 되돌리지 않으면 current가 하나도 없는 사건이 된다.
    """
    interview_id = _save_message_101(db_session)[0]
    event = db_session.get(MemoryEvent, interview_id)
    event.versions.append(
        MemoryVersion(
            version=99, content="미리 심은 충돌 행", version_status="superseded", event_state="scheduled",
            event_date=date(2026, 10, 19), source_message_id=125,
        )
    )
    db_session.commit()  # 롤백이 이 행까지 지우지 않도록 먼저 확정한다

    with pytest.raises(AppError) as exc:
        service.apply_change(db_session, interview_id, _correct_125())

    assert exc.value.code == "MEMORY_CHANGE_CONFLICT"
    assert exc.value.status_code == 409
    db_session.expire_all()
    event = db_session.get(MemoryEvent, interview_id)
    assert [(v.version, v.version_status) for v in event.versions] == [(1, "current"), (99, "superseded")]
    assert event.last_source_message_id == 101
    assert service.list_active_events(db_session, USER_A, CHAR_1).facts[0].event_date == date(2026, 10, 19)


def test_needs_review_holds_without_applying_and_can_be_applied_later(db_session: Session) -> None:
    """§7: 보류 반환 형식과 pending_review 표시·해제. 보류는 마지막 반영 메시지를 바꾸지 않아 같은 메시지로 다시 적용할 수 있다."""
    interview_id = _save_message_101(db_session)[0]
    held_request = _change(
        "correct", 125, content="10월 21일 오후 2시 피치회사 면접", changed_fields=["event_date"], event_date=date(2026, 10, 21),
        needs_review=True, review_reason="활성 면접 사건이 2개(피치회사 1차·2차)라 대상을 특정할 수 없음",
    )

    held = service.apply_change(db_session, interview_id, held_request)

    assert held.outcome == "held"
    assert held.review_reason.startswith("활성 면접 사건이 2개")
    assert held.fact.version == 1
    assert held.fact.pending_review is True
    event = db_session.get(MemoryEvent, interview_id)
    assert event.pending_review is True
    assert event.last_source_message_id == 101  # 보류는 반영이 아니다
    assert len(event.versions) == 1

    applied = service.apply_change(db_session, interview_id, _correct_125())  # 확인 뒤 같은 메시지로 다시

    assert applied.outcome == "applied"
    assert applied.fact.version == 2
    assert applied.fact.pending_review is False


def test_held_event_still_accepts_a_later_message(db_session: Session) -> None:
    interview_id = _save_message_101(db_session)[0]
    service.apply_change(
        db_session, interview_id, _change("cancel", 125, needs_review=True, review_reason="어느 면접인지 불분명"),
    )

    result = service.apply_change(db_session, interview_id, _change("cancel", 130))

    assert result.outcome == "applied"
    assert result.fact.event_state == "cancelled"
    assert result.fact.pending_review is False


def test_content_date_contradicting_event_date_is_held(db_session: Session) -> None:
    """전략 §4.3: 문장에 적힌 날짜와 계산한 event_date가 다르면 보류."""
    interview_id = _save_message_101(db_session)[0]

    result = service.apply_change(
        db_session, interview_id, _correct_125(content="10월 19일 오후 2시 피치회사 면접")  # 문장은 19일, 날짜는 21일
    )

    assert result.outcome == "held"
    assert "10월 19일" in result.review_reason and "10월 21일" in result.review_reason
    assert result.fact.version == 1
    assert db_session.get(MemoryEvent, interview_id).pending_review is True


def test_content_time_contradicting_inherited_time_is_held(db_session: Session) -> None:
    """문장은 오후 3시인데 changed_fields에 시각이 없어 14:00을 가져오게 되면 모순이다. 추출이 바뀐 항목을 빠뜨린 경우를 잡는다."""
    interview_id = _save_message_101(db_session)[0]

    result = service.apply_change(db_session, interview_id, _correct_125(content="10월 21일 오후 3시 피치회사 면접"))

    assert result.outcome == "held"
    assert "오후 3시" in result.review_reason and "14:00" in result.review_reason


def test_content_without_date_words_is_not_held(db_session: Session) -> None:
    spicy_id = _save_message_101(db_session)[1]

    result = service.apply_change(db_session, spicy_id, _change("correct", 125, content="매운 음식도 조금은 먹음"))

    assert result.outcome == "applied"


def test_delete_with_the_message_that_last_changed_the_event_is_409(db_session: Session) -> None:
    interview_id = _save_message_101(db_session)[0]
    service.apply_change(db_session, interview_id, _correct_125())

    with pytest.raises(AppError) as exc:
        service.delete_event(db_session, interview_id, USER_A, CHAR_1, source_message_id=125)

    assert exc.value.code == "MEMORY_CHANGE_CONFLICT"
    assert db_session.get(MemoryEvent, interview_id).deleted_at is None


@pytest.mark.parametrize(
    ("content", "event_date", "event_time", "expect_conflict"),
    [
        ("10월 21일 오후 2시 피치회사 면접", date(2026, 10, 21), time(14, 0), False),
        ("10월 21일 오후 2시 피치회사 면접", date(2026, 10, 19), time(14, 0), True),
        ("10월 21일 오후 3시 피치회사 면접", date(2026, 10, 21), time(14, 0), True),
        ("10월 21일 2시 면접", date(2026, 10, 21), time(14, 0), False),  # 오전·오후 없으면 14시와 같게 본다
        ("10월 21일 14시 30분 면접", date(2026, 10, 21), time(14, 30), False),
        ("3시 반 면접", date(2026, 10, 21), time(15, 30), False),
        ("3시 반 면접", date(2026, 10, 21), time(15, 0), True),
        ("오전 12시 면접", date(2026, 10, 21), time(0, 0), False),
        ("10월 21일 피치회사 면접, 시각 미정", date(2026, 10, 21), None, False),
        ("10월 21일 오후 2시 면접", date(2026, 10, 21), None, True),  # 문장에 시각이 있는데 값이 없다
        ("매운 음식도 조금은 먹음", None, None, False),
        ("3일 동안 부산 여행", date(2026, 10, 25), None, False),  # 월 없는 "3일"은 읽지 않는다
    ],
)
def test_content_schedule_conflict_rules(content: str, event_date, event_time, expect_conflict: bool) -> None:
    reason = service.content_schedule_conflict(content, event_date, event_time)

    assert (reason is not None) is expect_conflict, reason
