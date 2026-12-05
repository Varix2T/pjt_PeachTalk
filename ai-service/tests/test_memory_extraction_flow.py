"""기억 추출 4단계 검증과 전체 흐름 테스트 (S15P31C109-79). 단계별 부품은 test_memory_extraction.py에서 본다.

여기서는 (1) 서버 검증이 §4.3 규칙대로 거부·보류를 정하는지, (2) 0→1→2→3→4 흐름이 개발 DB와 가짜 LLM으로 끝까지 도는지,
(3) HTTP 주소가 보고를 그대로 돌려주는지 본다. 적용(저장·정정·삭제)이 일어나지 않는 것도 확인한다.
"""

import asyncio
import json
from collections.abc import Iterator
from datetime import date, datetime, time, timedelta, timezone

import pytest
from fastapi.testclient import TestClient
from sqlalchemy.orm import Session

from app.core.db import get_session
from app.memory import service
from app.memory.extraction import DELETE_CONFIDENCE_MIN, ExtractionError, extract, validate_candidates
from app.memory.llm import get_extract_llm, get_gate_llm
from app.memory.schemas import ExtractionInput, MemoryEventChange, MemoryEventCreate, MemoryFact, SourceMessage
from main import app
from tests.test_memory_embedding import FailingEmbedder, FakeEmbedder
from tests.test_memory_extraction import FakeLlm

KST = timezone(timedelta(hours=9))
USER_A = 990_001
CHAR_1 = 990_101

INTERVIEW_501 = MemoryFact(
    event_id=501, version_id=1, version=1, kind="schedule", content="사용자는 10월 19일 오후 2시에 피치회사 면접이 있음",
    event_date=date(2026, 10, 19), event_time=time(14, 0), event_state="scheduled", source_message_id=101,
)
FOOD_502 = MemoryFact(
    event_id=502, version_id=2, version=1, kind="preference",
    content="사용자는 매운 음식은 잘 못 먹지만 순한 로제 떡볶이는 좋아함", source_message_id=101,
)
PRESENTED = [INTERVIEW_501, FOOD_502]


def _raw(**fields) -> dict:
    """모델이 돌려주는 후보 JSON 한 개. 기본은 '판교 근무' 새 사실."""
    base = {
        "action": "create", "kind": "fact", "content": "사용자는 판교에서 근무함", "event_key": "work:판교",
        "event_date": None, "event_time": None, "target_event_id": None, "changed_fields": None,
        "evidence": [{"role": "user", "quote": "나 판교에서 일해"}], "confidence": 0.9,
        "needs_review": False, "review_reason": None,
    }
    base.update(fields)
    return base


def _llm_json(candidates: list[dict]) -> str:
    return json.dumps({"candidates": candidates}, ensure_ascii=False)


def _input(text: str, message_id: int) -> ExtractionInput:
    return ExtractionInput(
        user_id=USER_A, character_id=CHAR_1,
        message=SourceMessage(message_id=message_id, text=text, at=datetime(2026, 10, 15, 21, 0, tzinfo=KST)),
    )


def _create(session: Session, content: str, kind: str, key: str, message_id: int = 101, **extra) -> int:
    request = MemoryEventCreate(
        user_id=USER_A, character_id=CHAR_1, source_message_id=message_id, kind=kind, event_key=key, content=content, **extra
    )
    return service.create_event(session, request, FakeEmbedder()).event_id


# --- 4단계 서버 검증 ------------------------------------------------------------


def test_validate_message_125_correction_inherits_time_and_passes() -> None:
    raw = _raw(action="correct", kind="schedule", content="사용자는 10월 21일 오후 2시에 피치회사 면접이 있음",
               event_key="interview:피치회사", target_event_id=501, changed_fields=["event_date"], event_date="2026-10-21")

    accepted, rejected = validate_candidates([raw], PRESENTED)

    assert rejected == []
    assert accepted[0].target_event_id == 501 and accepted[0].needs_review is False
    assert accepted[0].event_time is None  # 시각은 서버 적용 때 기존 14:00을 이어 쓴다


def test_validate_drops_time_the_model_echoed_without_listing_it() -> None:
    # 2026-10-30 실제 호출: 125 "시간은 그대로"인데 event_time=14:00을 적어 왔다. 기존 값과 같으면 비운다.
    raw = _raw(action="correct", kind="schedule", content="사용자는 10월 21일 오후 2시에 피치회사 면접이 있음",
               target_event_id=501, changed_fields=["event_date"], event_date="2026-10-21", event_time="14:00")

    accepted, rejected = validate_candidates([raw], PRESENTED)

    assert rejected == []
    assert accepted[0].event_time is None and accepted[0].changed_fields == ["event_date"]


def test_validate_keeps_rejecting_unlisted_time_that_differs_from_current() -> None:
    raw = _raw(action="correct", kind="schedule", content="사용자는 10월 21일 오후 3시에 피치회사 면접이 있음",
               target_event_id=501, changed_fields=["event_date"], event_date="2026-10-21", event_time="15:00")

    accepted, rejected = validate_candidates([raw], PRESENTED)

    assert accepted == [] and "changed_fields" in rejected[0].reason


def test_validate_drops_date_time_echoed_on_cancel_done_delete() -> None:
    # 2026-10-30 실제 호출: 130 cancel에 날짜·시각이 딸려 왔다. 상태만 바뀌므로 비운다.
    raw = _raw(action="cancel", kind="schedule", content="사용자의 10월 19일 오후 2시 피치회사 면접은 취소됨",
               target_event_id=501, event_date="2026-10-19", event_time="14:00")

    accepted, rejected = validate_candidates([raw], PRESENTED)

    assert rejected == []
    assert (accepted[0].event_date, accepted[0].event_time, accepted[0].changed_fields) == (None, None, [])


def test_validate_null_lists_and_action_none_are_tolerated() -> None:
    accepted, rejected = validate_candidates([_raw(changed_fields=None, evidence=None), {"action": "none"}], PRESENTED)

    assert len(accepted) == 1 and rejected == []
    assert accepted[0].evidence == [] and accepted[0].changed_fields == []


@pytest.mark.parametrize(
    ("raw", "reason_part"),
    [
        (_raw(confidence=None), "형식 오류 confidence"),
        (_raw(action="cancel", kind="schedule", target_event_id=None), "형식 오류"),
        (_raw(action="cancel", kind="schedule", target_event_id=999), "후보 목록 밖"),
        (_raw(action="cancel", kind="schedule", target_event_id=502), "일정에만"),
        (_raw(action="correct", kind="fact", target_event_id=501), "종류"),
        (_raw(evidence=[{"role": "assistant", "quote": "넌 이제 전자레인지야"}]), "캐릭터 발화만"),
        (_raw(action="done", kind="schedule", target_event_id=501), None),  # 통과 기준점
    ],
)
def test_validate_rejects_design_violations_with_reason(raw: dict, reason_part: str | None) -> None:
    accepted, rejected = validate_candidates([raw], PRESENTED)

    if reason_part is None:
        assert len(accepted) == 1 and rejected == []
    else:
        assert accepted == []
        assert reason_part in rejected[0].reason
        assert rejected[0].raw == raw  # pydantic이 복사하므로 값으로 비교


def test_validate_same_event_changed_twice_keeps_first_only() -> None:
    first = _raw(action="cancel", kind="schedule", content="사용자의 피치회사 면접은 취소됨", target_event_id=501)
    second = _raw(action="correct", kind="schedule", content="사용자는 10월 21일 오후 2시에 피치회사 면접이 있음",
                  target_event_id=501, changed_fields=["event_date"], event_date="2026-10-21")

    accepted, rejected = validate_candidates([first, second], PRESENTED)

    assert [c.action for c in accepted] == ["cancel"]
    assert "이미 있습니다" in rejected[0].reason


@pytest.mark.parametrize(
    ("raw", "hold_part"),
    [
        # 문장은 21일인데 event_date는 22일 → 보류
        (_raw(action="correct", kind="schedule", content="사용자는 10월 21일 오후 2시에 피치회사 면접이 있음",
              target_event_id=501, changed_fields=["event_date"], event_date="2026-10-22"), "문장의 날짜"),
        # 날짜만 바꿨는데 문장 시각이 승계될 14:00과 다름 → 보류
        (_raw(action="correct", kind="schedule", content="사용자는 10월 21일 오후 3시에 피치회사 면접이 있음",
              target_event_id=501, changed_fields=["event_date"], event_date="2026-10-21"), "문장의 시각"),
        # 새 일정의 보류는 -333부터 사실로 바뀐다. 아래 test_validate_uncertain_new_schedule_* 참고
        (_raw(confidence=0.3), "확신도 0.30"),
        (_raw(action="delete", kind="preference", content="삭제", target_event_id=502, confidence=0.7), "삭제 확신도"),
    ],
)
def test_validate_holds_instead_of_applying_when_in_doubt(raw: dict, hold_part: str) -> None:
    accepted, rejected = validate_candidates([raw], PRESENTED)

    assert rejected == []
    assert accepted[0].needs_review is True
    assert hold_part in accepted[0].review_reason


def test_validate_keeps_models_own_review_reason() -> None:
    raw = _raw(action="delete", kind="preference", content="삭제", target_event_id=502, confidence=0.6,
               needs_review=True, review_reason="음식 얘기가 둘 중 어느 것인지 불명")

    accepted, _ = validate_candidates([raw], PRESENTED)

    assert accepted[0].review_reason == "음식 얘기가 둘 중 어느 것인지 불명"
    assert DELETE_CONFIDENCE_MIN > 0.6  # 하한에도 걸리지만 모델의 이유를 덮어쓰지 않는다


# --- 전체 흐름 (개발 DB + 가짜 LLM) ------------------------------------------------


def test_extract_message_101_creates_schedule_and_one_preference(db_session: Session) -> None:
    given = _input("10월 19일 오후 2시에 피치회사 면접이 있어. 매운 건 잘 못 먹지만 순한 로제 떡볶이는 좋아해.", 101)
    extract_llm = FakeLlm(_llm_json([
        _raw(kind="schedule", content="사용자는 10월 19일 오후 2시에 피치회사 면접이 있음", event_key="interview:피치회사",
             event_date="2026-10-19", event_time="14:00"),
        _raw(kind="preference", content="사용자는 매운 음식은 잘 못 먹지만 순한 로제 떡볶이는 좋아함", event_key="food:매운음식"),
    ]))

    report = asyncio.run(extract(db_session, given, FakeLlm("예"), extract_llm, FailingEmbedder()))

    assert report.stage == "extract" and report.gate.has_memory is True
    assert report.presented_event_ids == []  # 아직 기억이 없다
    assert [c.kind for c in report.result.candidates] == ["schedule", "preference"]
    assert report.result.source_message_id == 101
    assert [u.stage for u in report.usage] == ["gate", "extract"]  # 기억 0건이라 임베딩 생략
    assert "- 없음" in extract_llm.calls[0][1]["content"]
    assert service.list_active_events(db_session, USER_A, CHAR_1).facts == []  # 적용은 하지 않는다


def test_extract_message_125_sees_existing_interview_and_returns_correction(db_session: Session) -> None:
    interview = _create(db_session, "사용자는 10월 19일 오후 2시에 피치회사 면접이 있음", "schedule", "interview",
                        event_date=date(2026, 10, 19), event_time=time(14, 0))
    _create(db_session, "사용자는 매운 음식은 잘 못 먹지만 순한 로제 떡볶이는 좋아함", "preference", "food")
    extract_llm = FakeLlm(_llm_json([
        _raw(action="correct", kind="schedule", content="사용자는 10월 21일 오후 2시에 피치회사 면접이 있음",
             event_key="interview:피치회사", target_event_id=interview, changed_fields=["event_date"], event_date="2026-10-21"),
    ]))

    report = asyncio.run(
        extract(db_session, _input("그 면접 21일로 바뀌었어. 시간은 그대로야.", 125), FakeLlm("예"), extract_llm, FailingEmbedder())
    )

    assert f"- id {interview} | schedule | scheduled | 2026-10-19 14:00 |" in extract_llm.calls[0][1]["content"]
    assert report.presented_event_ids[0] == interview
    candidate = report.result.candidates[0]
    assert (candidate.action, candidate.target_event_id, candidate.changed_fields) == ("correct", interview, ["event_date"])
    assert candidate.needs_review is False
    history = service.get_event_history(db_session, interview, USER_A, CHAR_1)
    assert history.versions[-1].event_date == date(2026, 10, 19)  # 미적용


def test_extract_stops_at_rule_for_laughter_without_llm(db_session: Session) -> None:
    report = asyncio.run(extract(db_session, _input("ㅋㅋㅋㅋ", 171), FakeLlm(), FakeLlm(), None))

    assert report.stage == "rule" and report.usage == [] and report.gate is None


def test_extract_skips_rule_when_a_pending_event_exists(db_session: Session) -> None:
    food = _create(db_session, "사용자는 매운 음식을 잘 못 먹음", "preference", "food")
    held = MemoryEventChange(user_id=USER_A, character_id=CHAR_1, action="correct", content="바뀜", source_message_id=120,
                             needs_review=True, review_reason="대상 불명")
    service.apply_change(db_session, food, held)
    gate = FakeLlm("아니오")

    report = asyncio.run(extract(db_session, _input("ㅋㅋㅋ", 121), gate, FakeLlm(), None))

    assert report.stage == "gate"  # 규칙을 건너뛰고 게이트까지 갔다
    assert len(gate.calls) == 1


def test_extract_stops_at_gate_and_records_only_gate_usage(db_session: Session) -> None:
    report = asyncio.run(extract(db_session, _input("오늘 우울해서 빵 샀어", 171), FakeLlm("아니오"), FakeLlm(), None))

    assert report.stage == "gate" and report.gate.raw == "아니오"
    assert [u.stage for u in report.usage] == ["gate"]
    assert report.result.candidates == []


def test_extract_with_non_json_output_is_503_with_usage(db_session: Session) -> None:
    with pytest.raises(ExtractionError) as info:
        asyncio.run(extract(db_session, _input("면접 취소됐어", 130), FakeLlm("예"), FakeLlm("후보 없음"), None))

    assert [u.stage for u in info.value.usage] == ["gate", "extract"]
    assert "JSON" in info.value.message


def test_extract_rejected_candidates_are_reported_not_dropped(db_session: Session) -> None:
    extract_llm = FakeLlm(_llm_json([_raw(action="cancel", kind="schedule", content="취소", target_event_id=999)]))

    report = asyncio.run(extract(db_session, _input("면접 취소됐어", 130), FakeLlm("예"), extract_llm, None))

    assert report.result.candidates == []
    assert "후보 목록 밖" in report.rejected[0].reason


# --- HTTP 주소 ---------------------------------------------------------------------


@pytest.fixture
def client(db_session: Session) -> Iterator[TestClient]:
    gate, extract_llm = FakeLlm("예"), FakeLlm(_llm_json([_raw()]))
    app.dependency_overrides[get_session] = lambda: db_session
    app.dependency_overrides[get_gate_llm] = lambda: gate
    app.dependency_overrides[get_extract_llm] = lambda: extract_llm
    try:
        yield TestClient(app)
    finally:
        for dep in (get_session, get_gate_llm, get_extract_llm):
            app.dependency_overrides.pop(dep, None)


def test_post_extract_returns_report_json(client: TestClient) -> None:
    body = {
        "user_id": USER_A, "character_id": CHAR_1,
        "message": {"message_id": 150, "text": "나 판교에서 일해", "at": "2026-10-15T21:00:00+09:00"},
        "recent": [{"role": "assistant", "text": "어디서 일해?"}],
    }

    response = client.post("/memory/extract", json=body)

    assert response.status_code == 200, response.json()
    data = response.json()
    assert data["stage"] == "extract" and data["gate"] == {"has_memory": True, "raw": "예"}
    assert data["result"]["source_message_id"] == 150
    assert data["result"]["candidates"][0]["content"] == "사용자는 판교에서 근무함"
    assert [u["stage"] for u in data["usage"]] == ["gate", "extract"]


def test_post_extract_validates_input(client: TestClient) -> None:
    body = {"user_id": USER_A, "character_id": CHAR_1, "message": {"message_id": 150, "text": "x", "at": "2026-10-15T21:00:00"}}

    response = client.post("/memory/extract", json=body)

    assert response.status_code == 422
    assert "시간대" in response.json()["message"]


# --- 날짜가 있고 없음에 따라 후보 모양 맞추기 (S15P31C109-332) ---------------------

PLAN_503 = MemoryFact(
    event_id=503, version_id=3, version=1, kind="fact", content="사용자는 피치회사 면접을 볼 예정임", source_message_id=90,
)


def test_validate_schedule_without_date_is_kept_as_fact() -> None:
    """ "나 면접 보게 됐어": 날짜 없는 일정 제안을 거부하지 않고 사실로 받는다. 거부하면 기억이 하나도 남지 않는다."""
    raw = _raw(kind="schedule", content="사용자는 피치회사 면접을 보게 됨", event_key="interview:피치회사", event_time="14:00")
    adjusted: list[str] = []
    accepted, rejected = validate_candidates([raw], PRESENTED, adjusted)
    assert rejected == []
    assert (accepted[0].action, accepted[0].kind, accepted[0].event_date, accepted[0].event_time) == ("create", "fact", None, None)
    assert accepted[0].content == "사용자는 피치회사 면접을 보게 됨"
    assert adjusted == ["날짜 없는 일정 후보를 사실(fact)로 바꿔 받았습니다."]


@pytest.mark.parametrize("proposed_kind", ["schedule", "fact"])
def test_validate_date_added_to_non_schedule_becomes_new_schedule(proposed_kind: str) -> None:
    """ "면접 날짜는 19일이야"(대상이 날짜 없는 사실): 종류를 바꾸는 정정이라 거부되던 것을 새 일정으로 받는다."""
    raw = _raw(action="correct", kind=proposed_kind, content="사용자는 10월 19일에 피치회사 면접이 있음", event_key="interview:피치회사",
               target_event_id=503, changed_fields=["event_date"], event_date="2026-10-19")
    adjusted: list[str] = []
    accepted, rejected = validate_candidates([raw], [*PRESENTED, PLAN_503], adjusted)
    assert rejected == []
    candidate = accepted[0]
    assert (candidate.action, candidate.kind, candidate.target_event_id, candidate.changed_fields) == ("create", "schedule", None, [])
    assert (candidate.event_date, candidate.event_time, candidate.needs_review) == (date(2026, 10, 19), None, False)
    assert adjusted == ["사건 503(fact)에 날짜를 넣는 정정을 새 일정 만들기로 바꿔 받았습니다."]


def test_validate_kind_change_without_date_is_still_rejected() -> None:
    """날짜가 없는 종류 바꾸기는 받아 줄 근거가 없으므로 전처럼 거부한다."""
    raw = _raw(action="correct", kind="schedule", content="사용자는 피치회사 면접이 있음", event_key="interview:피치회사", target_event_id=503)
    accepted, rejected = validate_candidates([raw], [*PRESENTED, PLAN_503], [])
    assert accepted == [] and "종류" in rejected[0].reason


def test_validate_shape_fix_leaves_normal_candidates_alone() -> None:
    """날짜 있는 일정 만들기와 일정의 정정은 손대지 않는다. adjusted를 안 줘도 동작한다."""
    create = _raw(kind="schedule", content="사용자는 10월 25일에 부산 여행을 감", event_key="trip:부산", event_date="2026-10-25")
    correct = _raw(action="correct", kind="schedule", content="사용자는 10월 21일 오후 2시에 피치회사 면접이 있음", event_key="interview:피치회사",
                   target_event_id=501, changed_fields=["event_date"], event_date="2026-10-21")
    adjusted: list[str] = []
    accepted, rejected = validate_candidates([create, correct], PRESENTED, adjusted)
    assert rejected == [] and adjusted == []
    assert [(c.action, c.kind, c.target_event_id) for c in accepted] == [("create", "schedule", None), ("correct", "schedule", 501)]
    assert len(validate_candidates([create], PRESENTED)[0]) == 1


def test_extract_reports_adjusted_candidates(db_session: Session) -> None:
    """전체 흐름: 날짜 없는 사실이 저장된 사용자가 날짜를 말하면 새 일정 후보가 나오고 보고에 조정 내용이 남는다."""
    event_id = _create(db_session, "사용자는 피치회사 면접을 볼 예정임", "fact", "interview:피치회사", message_id=90)
    raw = _raw(action="correct", kind="schedule", content="사용자는 10월 19일에 피치회사 면접이 있음", event_key="interview:피치회사",
               target_event_id=event_id, changed_fields=["event_date"], event_date="2026-10-19")
    report = asyncio.run(extract(db_session, _input("면접 날짜는 10월 19일이야.", 126), FakeLlm("예"), FakeLlm(_llm_json([raw])), FakeEmbedder()))
    assert report.rejected == [] and len(report.adjusted) == 1
    candidate = report.result.candidates[0]
    assert (candidate.action, candidate.kind, candidate.event_date) == ("create", "schedule", date(2026, 10, 19))


# --- 확인이 필요한 새 일정은 날짜 없이 사용자의 말 그대로 (S15P31C109-333) -----------

SAID_AT = SourceMessage(message_id=126, text="다음 주에 피치회사 면접이 있어. 떨린다.", at=datetime(2026, 10, 15, 21, 0, tzinfo=KST))


def _guessed_schedule(**fields) -> dict:
    """모델이 날짜를 추정하고 확인이 필요하다고 표시한 새 일정."""
    base = _raw(kind="schedule", content="사용자는 2026년 10월 22일에 피치회사 면접이 있음", event_key="interview:피치회사",
                event_date="2026-10-22", evidence=[{"role": "user", "quote": "다음 주에 피치회사 면접이 있어"}],
                needs_review=True, review_reason="다음 주의 정확한 날짜를 몰라 추정함")
    base.update(fields)
    return base


def test_validate_uncertain_new_schedule_is_kept_as_what_user_said() -> None:
    """ "다음 주에 면접이 있어": 추정한 날짜를 저장하지 않고, 언제 무슨 말을 했는지를 사실로 남긴다."""
    adjusted: list[str] = []
    accepted, rejected = validate_candidates([_guessed_schedule()], PRESENTED, adjusted, SAID_AT)
    assert rejected == []
    candidate = accepted[0]
    assert (candidate.action, candidate.kind, candidate.event_date, candidate.event_time) == ("create", "fact", None, None)
    assert candidate.content == '사용자는 2026년 10월 15일에 "다음 주에 피치회사 면접이 있어"라고 말함'
    assert "10월 22일" not in candidate.content  # 추정한 날짜는 어디에도 남지 않는다
    assert (candidate.needs_review, candidate.review_reason) == (False, None)
    assert len(adjusted) == 1 and "다음 주의 정확한 날짜를 몰라 추정함" in adjusted[0]


def test_validate_uncertain_new_schedule_from_server_hold_and_quote_fallbacks() -> None:
    """서버가 건 보류(문장의 시각과 값이 다름)도 같은 길로 간다. 사용자 인용이 없으면 현재 메시지 본문을 쓴다."""
    mismatch = _raw(kind="schedule", content="사용자는 10월 25일 오전 10시에 치과 예약이 있음", event_key="dentist",
                    event_date="2026-10-25", event_time="14:00", evidence=[{"role": "user", "quote": "25일 오전 10시에 치과 가"}])
    adjusted: list[str] = []
    accepted, _ = validate_candidates([mismatch], PRESENTED, adjusted, SAID_AT)
    assert accepted[0].kind == "fact" and accepted[0].content == '사용자는 2026년 10월 15일에 "25일 오전 10시에 치과 가"라고 말함'
    assert "문장의 시각" in adjusted[0]

    no_user_quote = _guessed_schedule(evidence=[{"role": "assistant", "quote": "다음 주구나!"}, {"role": "user", "quote": "응"}])
    accepted, _ = validate_candidates([no_user_quote], PRESENTED, [], SAID_AT)
    assert accepted[0].content == '사용자는 2026년 10월 15일에 "응"라고 말함'

    without_evidence = _guessed_schedule(evidence=None)
    accepted, _ = validate_candidates([without_evidence], PRESENTED, [], SAID_AT)
    assert accepted[0].content == '사용자는 2026년 10월 15일에 "다음 주에 피치회사 면접이 있어. 떨린다."라고 말함'

    # 현재 메시지를 안 주면 말한 날짜 없이 인용만 남긴다. 인용도 메시지도 없으면 바꾸지 않는다(근거 없는 문장을 만들지 않는다)
    accepted, _ = validate_candidates([_guessed_schedule()], PRESENTED)
    assert accepted[0].content == '사용자는 "다음 주에 피치회사 면접이 있어"라고 말함'
    accepted, _ = validate_candidates([without_evidence], PRESENTED)
    assert (accepted[0].kind, accepted[0].needs_review) == ("schedule", True)


def test_validate_uncertain_rule_leaves_other_candidates_alone() -> None:
    """확실한 새 일정, 기존 일정의 보류 정정, 일정이 아닌 새 기억의 보류는 바뀌지 않는다."""
    sure = _guessed_schedule(needs_review=False, review_reason=None)
    held_correction = _raw(action="correct", kind="schedule", content="사용자는 10월 21일 오후 2시에 피치회사 면접이 있음",
                           event_key="interview:피치회사", target_event_id=501, changed_fields=["event_date"], event_date="2026-10-21",
                           needs_review=True, review_reason="어느 면접인지 애매함")
    unsure_fact = _raw(needs_review=True, review_reason="농담일 수 있음")
    adjusted: list[str] = []
    accepted, rejected = validate_candidates([sure, held_correction, unsure_fact], PRESENTED, adjusted, SAID_AT)
    assert rejected == [] and adjusted == []
    assert [(c.action, c.kind, c.needs_review) for c in accepted] == [
        ("create", "schedule", False), ("correct", "schedule", True), ("create", "fact", True)]
    assert accepted[0].event_date == date(2026, 10, 22)


def test_extract_keeps_uncertain_new_schedule_as_said_then_accepts_the_date(db_session: Session) -> None:
    """전체 흐름: "다음 주에"는 말 그대로 사실로, 뒤이어 날짜를 말하면 그 사실을 가리킨 정정이 새 일정이 된다(-332 규칙)."""
    first = asyncio.run(extract(db_session, _input("다음 주에 피치회사 면접이 있어.", 126), FakeLlm("예"),
                                FakeLlm(_llm_json([_guessed_schedule()])), FakeEmbedder()))
    said = first.result.candidates[0]
    assert said.kind == "fact" and said.content == '사용자는 2026년 10월 15일에 "다음 주에 피치회사 면접이 있어"라고 말함'
    assert len(first.adjusted) == 1

    event_id = _create(db_session, said.content, "fact", said.event_key, message_id=126)
    dated = _raw(action="correct", kind="schedule", content="사용자는 10월 20일에 피치회사 면접이 있음", event_key="interview:피치회사",
                 target_event_id=event_id, changed_fields=["event_date"], event_date="2026-10-20",
                 evidence=[{"role": "user", "quote": "면접이 20일로 잡혔어"}])
    second = asyncio.run(extract(db_session, _input("면접이 20일로 잡혔어.", 127), FakeLlm("예"), FakeLlm(_llm_json([dated])), FakeEmbedder()))
    candidate = second.result.candidates[0]
    assert (candidate.action, candidate.kind, candidate.event_date, candidate.needs_review) == ("create", "schedule", date(2026, 10, 20), False)
