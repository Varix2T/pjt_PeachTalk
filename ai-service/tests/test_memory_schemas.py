"""기억 입출력 형식 테스트. 면접 예시가 샘플 데이터 역할을 겸한다. (-146에서 v3 열로 맞춤)"""

from datetime import date, datetime, time, timedelta, timezone

import pytest
from pydantic import ValidationError

from app.memory.schemas import (
    ContextRequest,
    EvidenceItem,
    ExtractionResult,
    MemoryCandidate,
    MemoryContext,
    MemoryEventCreate,
    MemoryEventHistory,
    MemoryFact,
    MemoryVersionItem,
)

KST = timezone(timedelta(hours=9))


# --- 기억 후보 ---------------------------------------------------------------


def test_message_101_extracts_schedule_and_two_preferences() -> None:
    result = ExtractionResult(
        user_id=1,
        character_id=1,
        source_message_id=101,
        message_at=datetime(2026, 10, 12, 20, 0, tzinfo=KST),
        candidates=[
            MemoryCandidate(
                action="create",
                kind="schedule",
                content="10월 19일 오후 2시 피치회사 면접",
                event_key="interview:피치회사",
                event_date=date(2026, 10, 19),
                event_time=time(14, 0),
                evidence=[EvidenceItem(role="user", quote="10월 19일 오후 2시에 피치회사 면접이 있어")],
                confidence=0.95,
            ),
            MemoryCandidate(
                action="create",
                kind="preference",
                content="매운 음식을 잘 못 먹음",
                event_key="food:매운음식",
                confidence=0.9,
            ),
            MemoryCandidate(
                action="create",
                kind="preference",
                content="순한 로제 떡볶이는 좋아함",
                event_key="food:순한로제떡볶이",
                confidence=0.9,
            ),
        ],
    )

    assert len(result.candidates) == 3
    assert result.candidates[0].event_date.isoformat() == "2026-10-19"
    assert result.candidates[0].event_time == time(14, 0)


def test_message_at_requires_timezone() -> None:
    # 발화 시각은 "순간"이라 시간대가 필요하다. 일정 값(event_date·event_time)과는 다르다.
    with pytest.raises(ValidationError) as exc_info:
        ExtractionResult(user_id=1, character_id=1, source_message_id=101, message_at=datetime(2026, 10, 12, 20, 0))

    assert "시간대가 있어야 합니다" in str(exc_info.value)


def test_message_125_is_a_correction_targeting_existing_event() -> None:
    candidate = MemoryCandidate(
        action="correct",
        kind="schedule",
        content="10월 21일 오후 2시 피치회사 면접",
        event_key="interview:피치회사",
        changed_fields=["event_date"],  # "시간은 그대로야" → event_time은 목록 밖, 값도 비운다
        event_date=date(2026, 10, 21),
        target_event_id=1,
        confidence=0.9,
    )

    assert candidate.target_event_id == 1
    assert candidate.event_time is None


def test_message_130_cancel_and_done_need_only_target() -> None:
    cancel = MemoryCandidate(
        action="cancel", kind="schedule", content="면접 취소", event_key="interview:피치회사",
        target_event_id=1, confidence=0.9,
    )
    done = MemoryCandidate(
        action="done", kind="schedule", content="면접 봄", event_key="interview:피치회사",
        target_event_id=1, confidence=0.9,
    )

    assert cancel.event_date is None
    assert done.action == "done"


def test_ambiguous_target_is_marked_for_review() -> None:
    candidate = MemoryCandidate(
        action="correct",
        kind="schedule",
        content="그 면접 21일로 변경",
        event_key="interview:?",
        changed_fields=["event_date"],
        event_date=date(2026, 10, 21),
        target_event_id=1,
        confidence=0.4,
        needs_review=True,
        review_reason="활성 면접 사건이 2개(피치회사 1차·2차)라 대상을 특정할 수 없음",
    )

    assert candidate.needs_review is True


@pytest.mark.parametrize(
    ("fields", "expected_message"),
    [
        (
            {"action": "create", "kind": "schedule", "event_date": None},
            "schedule 후보에는 event_date가 필요합니다",
        ),
        (
            {"action": "create", "kind": "schedule", "event_time": time(14, 0)},
            "event_time만 있고 event_date가 없습니다",
        ),
        (
            {"action": "create", "kind": "preference", "event_date": date(2026, 10, 19)},
            "preference 기억에는 event_date·event_time을 넣지 않습니다",
        ),
        (
            {"action": "cancel", "kind": "preference", "target_event_id": 1},
            "cancel·done은 schedule 후보에만",
        ),
        (
            {"action": "correct", "kind": "preference", "target_event_id": None},
            "correct 후보에는 target_event_id가 필요합니다",
        ),
        (
            {"action": "done", "kind": "schedule", "target_event_id": None},
            "done 후보에는 target_event_id가 필요합니다",
        ),
        (
            {"action": "create", "kind": "preference", "target_event_id": 1},
            "create 후보에는 target_event_id를 넣지 않습니다",
        ),
        (
            {"action": "create", "kind": "preference", "needs_review": True},
            "review_reason을 적어야 합니다",
        ),
        (
            {"action": "create", "kind": "preference", "confidence": 1.5},
            "less than or equal to 1",
        ),
        (
            {"action": "create", "kind": "preference", "evidence": [{"role": "narrator", "quote": "x"}]},
            "Input should be 'user' or 'assistant'",
        ),
    ],
)
def test_invalid_candidates_are_rejected(fields: dict, expected_message: str) -> None:
    base = {"content": "x", "event_key": "k", "confidence": 0.9}

    with pytest.raises(ValidationError) as exc_info:
        MemoryCandidate(**{**base, **fields})

    assert expected_message in str(exc_info.value)


def test_unknown_field_is_rejected() -> None:
    # LLM이 정하지 않은 필드를 만들어 내면 조용히 무시하지 않고 거부한다. v2의 event_at도 마찬가지다.
    with pytest.raises(ValidationError):
        MemoryCandidate(action="create", kind="fact", content="x", event_key="k", confidence=0.9, extra="?")
    with pytest.raises(ValidationError):
        MemoryCandidate(
            action="create", kind="fact", content="x", event_key="k", confidence=0.9,
            event_at=datetime(2026, 10, 19, 14, 0, tzinfo=KST),
        )


# --- 기억 Context --------------------------------------------------------------


def _fact(**overrides) -> MemoryFact:
    base = dict(
        event_id=1,
        version_id=4,
        version=2,
        kind="schedule",
        content="10월 21일 오후 2시 피치회사 면접",
        event_date=date(2026, 10, 21),
        event_time=time(14, 0),
        event_state="scheduled",
        source_message_id=125,
    )
    return MemoryFact(**{**base, **overrides})


def test_context_request_defaults() -> None:
    request = ContextRequest(user_id=1, character_id=1, query="면접 끝나고 뭘 먹을까?")

    assert request.max_items == 10
    assert request.max_chars == 1500


def test_context_ok_with_facts() -> None:
    context = MemoryContext(status="ok", user_id=1, character_id=1, facts=[_fact()])

    assert context.facts[0].version_id == 4
    assert context.truncated is False


def test_context_empty_means_no_memory_not_failure() -> None:
    context = MemoryContext(status="empty", user_id=1, character_id=1)

    assert context.facts == []
    assert context.message is None


def test_context_unavailable_requires_reason() -> None:
    context = MemoryContext(
        status="unavailable", user_id=1, character_id=1, message="DB에 연결할 수 없습니다."
    )

    assert context.facts == []

    with pytest.raises(ValidationError):
        MemoryContext(status="unavailable", user_id=1, character_id=1)


def test_context_status_and_facts_must_agree() -> None:
    with pytest.raises(ValidationError):
        MemoryContext(status="ok", user_id=1, character_id=1, facts=[])

    with pytest.raises(ValidationError):
        MemoryContext(status="empty", user_id=1, character_id=1, facts=[_fact()])


def test_context_serializes_date_and_hhmm_time() -> None:
    context = MemoryContext(status="ok", user_id=1, character_id=1, facts=[_fact()])

    payload = context.model_dump(mode="json")

    assert payload["facts"][0]["event_date"] == "2026-10-21"
    assert payload["facts"][0]["event_time"] == "14:00"
    assert payload["facts"][0]["event_state"] == "scheduled"
    assert payload["status"] == "ok"


def test_fact_without_time_serializes_null_time() -> None:
    payload = _fact(event_time=None).model_dump(mode="json")

    assert payload["event_date"] == "2026-10-21"
    assert payload["event_time"] is None


def test_cancelled_schedule_is_a_valid_fact() -> None:
    fact = _fact(version_id=5, version=3, content="10월 21일 피치회사 면접 취소됨", event_state="cancelled")

    assert fact.event_state == "cancelled"


@pytest.mark.parametrize(
    ("fields", "expected_message"),
    [
        ({"kind": "schedule", "event_state": None}, "schedule 기억에는 event_state가 있어야 합니다"),
        ({"kind": "schedule", "event_date": None, "event_time": None}, "schedule 기억에는 event_date가 있어야 합니다"),
        ({"kind": "schedule", "event_date": None}, "event_time만 있고 event_date가 없습니다"),
        (
            {"kind": "preference", "event_date": None, "event_time": None},
            "preference 기억에는 event_state를 넣지 않습니다",
        ),
        (
            {"kind": "preference", "event_state": None},
            "preference 기억에는 event_date·event_time을 넣지 않습니다",
        ),
        ({"event_state": "active"}, "Input should be 'scheduled', 'cancelled' or 'done'"),
    ],
)
def test_invalid_facts_are_rejected(fields: dict, expected_message: str) -> None:
    with pytest.raises(ValidationError) as exc_info:
        _fact(**fields)

    assert expected_message in str(exc_info.value)


# --- 기억 저장·조회 (/memory/events) ---------------------------------------------


def _create(**overrides) -> MemoryEventCreate:
    base = dict(
        user_id=1,
        character_id=1,
        kind="schedule",
        event_key="interview:피치회사",
        content="10월 19일 오후 2시 피치회사 면접",
        event_date=date(2026, 10, 19),
        event_time=time(14, 0),
        source_message_id=101,
    )
    return MemoryEventCreate(**{**base, **overrides})


def test_create_schedule_from_message_101() -> None:
    request = _create()

    assert request.event_date == date(2026, 10, 19)
    assert request.event_time == time(14, 0)
    assert request.evidence is None


def test_create_schedule_with_date_only() -> None:
    request = _create(event_time=None)

    assert request.event_time is None


def test_create_preference_without_date() -> None:
    request = _create(
        kind="preference",
        event_key="food:순한로제떡볶이",
        content="순한 로제 떡볶이는 좋아함",
        event_date=None,
        event_time=None,
    )

    assert request.event_date is None


def test_create_accepts_hhmm_string_and_strips_spaces() -> None:
    request = _create(content="  10월 19일 오후 2시 피치회사 면접  ", event_date="2026-10-19", event_time="14:00")

    assert request.content == "10월 19일 오후 2시 피치회사 면접"
    assert request.event_time == time(14, 0)


@pytest.mark.parametrize(
    ("fields", "expected_message"),
    [
        ({"kind": "schedule", "event_date": None, "event_time": None}, "schedule 기억에는 event_date가 필요합니다"),
        ({"kind": "schedule", "event_date": None}, "event_time만 있고 event_date가 없습니다"),
        (
            {"kind": "preference", "event_time": None},
            "preference 기억에는 event_date·event_time을 넣지 않습니다",
        ),
        ({"content": "   "}, "at least 1 character"),
        ({"event_key": ""}, "at least 1 character"),
        ({"kind": "hobby"}, "Input should be 'schedule', 'preference', 'fact' or 'episode'"),
        ({"user_id": 0}, "greater than 0"),
        ({"character_id": -1}, "greater than 0"),
        ({"source_message_id": 0}, "greater than 0"),
        ({"evidence": [{"role": "user", "quote": "   "}]}, "at least 1 character"),
    ],
)
def test_invalid_create_requests_are_rejected(fields: dict, expected_message: str) -> None:
    with pytest.raises(ValidationError) as exc_info:
        _create(**fields)

    assert expected_message in str(exc_info.value)


def test_create_rejects_unknown_field() -> None:
    # 저장 경로에서 정하지 않은 값(예: version_status, version)을 호출 측이 지정하지 못하게 한다.
    with pytest.raises(ValidationError):
        _create(version_status="current")
    with pytest.raises(ValidationError):
        _create(event_at=datetime(2026, 10, 19, 14, 0, tzinfo=KST))  # v2의 옛 필드


def test_history_lists_versions_with_two_axis_status() -> None:
    history = MemoryEventHistory(
        event_id=1,
        user_id=1,
        character_id=1,
        kind="schedule",
        event_key="interview:피치회사",
        versions=[
            MemoryVersionItem(
                version_id=1,
                version=1,
                content="10월 19일 오후 2시 피치회사 면접",
                event_date=date(2026, 10, 19),
                event_time=time(14, 0),
                version_status="superseded",
                event_state="scheduled",
                source_message_id=101,
                created_at=datetime(2026, 10, 12, 20, 0, tzinfo=KST),
            ),
            MemoryVersionItem(
                version_id=4,
                version=2,
                content="10월 21일 오후 2시 피치회사 면접",
                event_date=date(2026, 10, 21),
                event_time=time(14, 0),
                version_status="current",
                event_state="scheduled",
                source_message_id=125,
                created_at=datetime(2026, 10, 15, 21, 0, tzinfo=KST),
            ),
        ],
    )

    assert [(v.version_status, v.event_state) for v in history.versions] == [
        ("superseded", "scheduled"),
        ("current", "scheduled"),
    ]
    assert history.pending_review is False
    assert history.model_dump(mode="json")["versions"][1]["event_time"] == "14:00"

    # v2의 상태값(active/cancelled)은 version_status로 받지 않는다.
    with pytest.raises(ValidationError):
        MemoryVersionItem(**{**history.versions[0].model_dump(), "version_status": "active"})
    with pytest.raises(ValidationError):
        MemoryVersionItem(**{**history.versions[0].model_dump(), "version_status": "cancelled"})


# --- 변경 요청 형식 (S15P31C109-78) ---------------------------------------------------


def test_change_correct_requires_content() -> None:
    from app.memory.schemas import MemoryEventChange

    with pytest.raises(ValidationError):
        MemoryEventChange(user_id=1, character_id=1, action="correct", source_message_id=125)


def test_change_cancel_rejects_date_and_time() -> None:
    from app.memory.schemas import MemoryEventChange

    with pytest.raises(ValidationError):
        MemoryEventChange(user_id=1, character_id=1, action="cancel", source_message_id=130, event_date=date(2026, 10, 21))


def test_change_correct_time_only_inherits_date_via_changed_fields() -> None:
    """A안: changed_fields에 event_time만 있으면 날짜는 기존 값을 가져오므로 시각만 보내도 형식상 유효하다."""
    from app.memory.schemas import MemoryEventChange

    change = MemoryEventChange(
        user_id=1,
        character_id=1,
        action="correct",
        source_message_id=126,
        content="21일 오후 3시 면접",
        changed_fields=["event_time"],
        event_time=time(15, 0),
    )

    assert change.event_date is None
    assert change.event_time == time(15, 0)


def test_change_correct_can_clear_time_but_not_date() -> None:
    from app.memory.schemas import MemoryEventChange

    cleared = MemoryEventChange(
        user_id=1, character_id=1, action="correct", source_message_id=127, content="면접, 시각 미정", changed_fields=["event_time"]
    )
    assert cleared.event_time is None

    with pytest.raises(ValidationError):  # 일정의 날짜는 비울 수 없다
        MemoryEventChange(
            user_id=1, character_id=1, action="correct", source_message_id=127, content="x", changed_fields=["event_date"]
        )


def test_change_value_outside_changed_fields_is_rejected() -> None:
    """값을 보냈는데 목록에 없으면 "안 바뀜"인지 "바뀜"인지 모호하므로 거부한다."""
    from app.memory.schemas import MemoryEventChange

    with pytest.raises(ValidationError):
        MemoryEventChange(
            user_id=1, character_id=1, action="correct", source_message_id=125, content="x", event_date=date(2026, 10, 21)
        )


def test_candidate_changed_fields_only_for_correct() -> None:
    with pytest.raises(ValidationError):
        MemoryCandidate(
            action="cancel",
            kind="schedule",
            content="면접 취소",
            event_key="interview:피치회사",
            target_event_id=501,
            changed_fields=["event_date"],
            confidence=0.9,
        )


def test_candidate_correct_without_date_is_allowed_when_date_unchanged() -> None:
    """정정 후보는 바뀐 항목만 보내므로, 날짜를 안 바꾼 일정 정정에는 event_date가 없어도 된다."""
    candidate = MemoryCandidate(
        action="correct",
        kind="schedule",
        content="10월 19일 오후 3시 피치회사 면접",
        event_key="interview:피치회사",
        target_event_id=501,
        changed_fields=["event_time"],
        event_time=time(15, 0),
        confidence=0.9,
    )

    assert candidate.event_date is None


def test_change_does_not_accept_delete() -> None:
    from app.memory.schemas import MemoryEventChange

    with pytest.raises(ValidationError):
        MemoryEventChange(user_id=1, character_id=1, action="delete", source_message_id=140)


# --- 보류 형식 (S15P31C109-148) --------------------------------------------------------------


def test_change_needs_review_requires_reason() -> None:
    from app.memory.schemas import MemoryEventChange

    with pytest.raises(ValidationError):
        MemoryEventChange(user_id=1, character_id=1, action="cancel", source_message_id=130, needs_review=True)


def test_change_result_held_and_reason_go_together() -> None:
    from app.memory.schemas import MemoryChangeResult, MemoryFact

    fact = MemoryFact(
        event_id=1, version_id=1, version=1, kind="preference", content="매운 음식을 잘 못 먹음", source_message_id=101
    )
    assert MemoryChangeResult(outcome="held", fact=fact, review_reason="모호").review_reason == "모호"
    with pytest.raises(ValidationError):
        MemoryChangeResult(outcome="held", fact=fact)
    with pytest.raises(ValidationError):
        MemoryChangeResult(outcome="applied", fact=fact, review_reason="이유가 있으면 안 된다")


# --- 기억 추출 입력·보고 (S15P31C109-79) ------------------------------------------

from app.memory.schemas import (  # noqa: E402  (이 절에서만 쓰는 형식)
    ExtractionInput,
    ExtractionReport,
    GateVerdict,
    LlmCallUsage,
    RecentMessage,
    RejectedCandidate,
    SourceMessage,
)


def _message_125_input() -> ExtractionInput:
    """125 "그 면접 21일로 바뀌었어" + 직전 1턴."""
    return ExtractionInput(
        user_id=1,
        character_id=10,
        message=SourceMessage(
            message_id=125, text="그 면접 21일로 바뀌었어. 시간은 그대로야.", at=datetime(2026, 10, 15, 21, 0, tzinfo=KST)
        ),
        recent=[
            RecentMessage(role="user", text="ㅋㅋㅋ 그렇구나", message_id=123),
            RecentMessage(role="assistant", text="응응! 또 무슨 얘기 해 줄래?"),
        ],
    )


def _empty_result(message_id: int = 125) -> ExtractionResult:
    return ExtractionResult(
        user_id=1, character_id=10, source_message_id=message_id, message_at=datetime(2026, 10, 15, 21, 0, tzinfo=KST)
    )


def test_extraction_input_keeps_recent_turns_in_order() -> None:
    given = _message_125_input()

    assert given.message.message_id == 125
    assert [item.role for item in given.recent] == ["user", "assistant"]
    assert given.recent[1].message_id is None  # 캐릭터 발화는 번호가 없어도 된다


def test_extraction_input_requires_timezone_on_message_at() -> None:
    with pytest.raises(ValidationError, match="시간대"):
        SourceMessage(message_id=125, text="면접 취소됐어", at=datetime(2026, 10, 15, 21, 0))


def test_extraction_input_rejects_recent_message_newer_than_current() -> None:
    with pytest.raises(ValidationError, match="직전 발화"):
        ExtractionInput(
            user_id=1,
            character_id=10,
            message=SourceMessage(message_id=125, text="면접 취소됐어", at=datetime(2026, 10, 15, 21, 0, tzinfo=KST)),
            recent=[RecentMessage(role="user", text="나중 메시지", message_id=126)],
        )


def test_extraction_input_limits_recent_to_two_turns() -> None:
    too_many = [RecentMessage(role="user", text=f"말 {i}") for i in range(5)]
    with pytest.raises(ValidationError):
        ExtractionInput(
            user_id=1,
            character_id=10,
            message=SourceMessage(message_id=125, text="면접 취소됐어", at=datetime(2026, 10, 15, 21, 0, tzinfo=KST)),
            recent=too_many,
        )


def test_report_stopped_at_rule_has_no_llm_calls_or_candidates() -> None:
    report = ExtractionReport(result=_empty_result(171), stage="rule")

    assert report.gate is None
    assert report.usage == []
    assert report.result.candidates == []


def test_report_stopped_at_gate_records_verdict_and_usage() -> None:
    report = ExtractionReport(
        result=_empty_result(171),
        stage="gate",
        gate=GateVerdict(has_memory=False, raw="아니오"),
        usage=[LlmCallUsage(stage="gate", model="gate-model", prompt_tokens=120, completion_tokens=2, elapsed_ms=350)],
    )

    assert report.stage == "gate"
    assert report.usage[0].ok is True


def test_report_with_extraction_lists_presented_events_and_rejections() -> None:
    accepted = MemoryCandidate(
        action="correct",
        kind="schedule",
        content="사용자는 10월 21일 오후 2시에 피치회사 면접이 있음",
        event_key="interview:피치회사",
        target_event_id=501,
        changed_fields=["event_date"],
        event_date=date(2026, 10, 21),
        confidence=0.9,
    )
    report = ExtractionReport(
        result=ExtractionResult(
            user_id=1,
            character_id=10,
            source_message_id=125,
            message_at=datetime(2026, 10, 15, 21, 0, tzinfo=KST),
            candidates=[accepted],
        ),
        stage="extract",
        gate=GateVerdict(has_memory=True, raw="예"),
        presented_event_ids=[501, 502],
        rejected=[RejectedCandidate(reason="target_event_id 999는 보여 준 후보 밖입니다.", raw={"action": "cancel", "target_event_id": 999})],
        usage=[
            LlmCallUsage(stage="gate", model="gate-model", prompt_tokens=120, completion_tokens=2, elapsed_ms=300),
            LlmCallUsage(stage="embedding", model="text-embedding-3-small", elapsed_ms=200),
            LlmCallUsage(stage="extract", model="extract-model", prompt_tokens=900, completion_tokens=150, elapsed_ms=2100),
        ],
    )

    assert report.result.candidates[0].target_event_id == 501
    assert len(report.rejected) == 1
    assert [u.stage for u in report.usage] == ["gate", "embedding", "extract"]


def test_report_rejects_target_outside_presented_events() -> None:
    stray = MemoryCandidate(
        action="cancel", kind="schedule", content="면접 취소", event_key="interview", target_event_id=999, confidence=0.9
    )
    with pytest.raises(ValidationError, match="보여 준 사건 목록 밖"):
        ExtractionReport(
            result=ExtractionResult(
                user_id=1,
                character_id=10,
                source_message_id=130,
                message_at=datetime(2026, 10, 16, 22, 0, tzinfo=KST),
                candidates=[stray],
            ),
            stage="extract",
            gate=GateVerdict(has_memory=True, raw="예"),
            presented_event_ids=[501],
        )


@pytest.mark.parametrize(
    ("fields", "expected_message"),
    [
        ({"stage": "rule", "gate": GateVerdict(has_memory=False, raw="아니오")}, "rule이면"),
        ({"stage": "gate", "gate": GateVerdict(has_memory=True, raw="예")}, "'없음'이어야"),
        ({"stage": "gate"}, "'없음'이어야"),
        ({"stage": "extract"}, "'있음'이어야"),
        ({"stage": "extract", "gate": GateVerdict(has_memory=True, raw="예"), "presented_event_ids": [1, 1]}, "두 번"),
        ({"stage": "extract", "gate": GateVerdict(has_memory=True, raw="예"), "usage": [{"stage": "gate", "elapsed_ms": -1}]}, "greater than or equal"),
    ],
)
def test_report_stage_and_contents_must_agree(fields: dict, expected_message: str) -> None:
    with pytest.raises(ValidationError, match=expected_message):
        ExtractionReport(result=_empty_result(), **fields)
