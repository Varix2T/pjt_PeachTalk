"""응답 뒤 기억 추출·적용 최소판 테스트 (S15P31C109-228). 실제 개발 DB를 쓰고 끝나면 되돌린다. LLM은 가짜.

학습 예시를 /chat 요청(-118 계약, camelCase) 모양으로 순서대로 넣어 전략 §5.2의 행 변화가 나오는지 본다.
"""

import asyncio
from datetime import date, datetime, time, timedelta, timezone

import pytest
from sqlalchemy.orm import Session

from app.memory import service, worker
from app.memory.extraction import ExtractionError
from app.memory.llm import MemoryLlmError
from app.memory.worker import already_processed, extraction_input_from_chat, run_after_reply
from tests.test_memory_extraction import FakeLlm
from tests.test_memory_extraction_flow import _llm_json, _raw

KST = timezone(timedelta(hours=9))
USER_A = 990_001
CHAR_1 = 990_101


def _chat(message_id: int, text: str, at: str, history: list[dict] | None = None) -> dict:
    """-118 계약 모양. persona 등 추출과 무관한 필드도 섞어 둔다."""
    return {
        "userId": USER_A,
        "characterId": CHAR_1,
        "message": {"id": message_id, "role": "user", "text": text, "createdAt": at},
        "history": history or [],
        "persona": {"name": "아야", "profile": "...", "version": 3},
    }


# --- 변환 --------------------------------------------------------------------------------


def test_chat_body_becomes_extraction_input_with_last_two_turns() -> None:
    history = [
        {"id": 120, "role": "user", "text": "옛날 말", "createdAt": "2026-10-15T20:50:00+09:00"},
        {"id": 121, "role": "assistant", "text": "옛날 답", "createdAt": "2026-10-15T20:50:05+09:00"},
        {"id": 122, "role": "user", "text": "ㅋㅋ", "createdAt": "2026-10-15T20:55:00+09:00"},
        {"id": 123, "role": "assistant", "text": "응응!", "createdAt": "2026-10-15T20:55:05+09:00"},
        {"id": 124, "role": "user", "text": "면접 어떻게 됐어?", "createdAt": "2026-10-15T20:58:00+09:00"},
        {"id": 125, "role": "assistant", "text": "면접 취소된 거야?", "createdAt": "2026-10-15T20:58:05+09:00"},
    ]

    given = extraction_input_from_chat(_chat(126, "응", "2026-10-15T21:00:00+09:00", history))

    assert (given.user_id, given.character_id, given.message.message_id) == (USER_A, CHAR_1, 126)
    assert given.message.at == datetime(2026, 10, 15, 21, 0, tzinfo=KST)
    assert [(r.role, r.message_id) for r in given.recent] == [("user", 122), ("assistant", 123), ("user", 124), ("assistant", 125)]


def test_chat_body_without_history_is_fine_and_blank_lines_are_dropped() -> None:
    given = extraction_input_from_chat(_chat(101, "면접 있어", "2026-10-12T20:00:00+09:00", [{"role": "assistant", "text": "  "}]))

    assert given.recent == []


@pytest.mark.parametrize(
    ("message", "expected"),
    [
        ({"role": "user", "text": "x", "createdAt": "2026-10-12T20:00:00+09:00"}, "id와 createdAt"),
        ({"id": 1, "role": "user", "text": "x"}, "id와 createdAt"),
        ({"id": 1, "role": "assistant", "text": "x", "createdAt": "2026-10-12T20:00:00+09:00"}, "사용자 메시지"),
    ],
)
def test_chat_body_needs_user_message_with_id_and_time(message: dict, expected: str) -> None:
    body = {"userId": USER_A, "characterId": CHAR_1, "message": message, "history": []}

    with pytest.raises(ValueError, match=expected):
        extraction_input_from_chat(body)


# --- 적용 (개발 DB) ---------------------------------------------------------------------------


def _run(session: Session, body: dict, gate: str, extract_json: str | None, embedder=None) -> worker.AfterReplyResult:
    given = extraction_input_from_chat(body)
    extract_llm = FakeLlm(extract_json) if extract_json is not None else FakeLlm()
    return asyncio.run(run_after_reply(given, session=session, gate_llm=FakeLlm(gate), extract_llm=extract_llm, embedder=embedder))


def _active(session: Session) -> list:
    return service.list_active_events(session, USER_A, CHAR_1).facts


def test_learning_example_101_to_140_matches_strategy_rows(db_session: Session) -> None:
    # 101: 일정 1 + 취향 1
    r101 = _run(db_session, _chat(101, "10월 19일 오후 2시에 피치회사 면접이 있어. 매운 건 잘 못 먹지만 순한 로제 떡볶이는 좋아해.", "2026-10-12T20:00:00+09:00"), "예", _llm_json([
        _raw(kind="schedule", content="사용자는 10월 19일 오후 2시에 피치회사 면접이 있음", event_key="interview:피치회사", event_date="2026-10-19", event_time="14:00"),
        _raw(kind="preference", content="사용자는 매운 음식은 잘 못 먹지만 순한 로제 떡볶이는 좋아함", event_key="food:매운음식"),
    ]))
    assert r101.error is None and len(r101.applied) == 2
    facts = _active(db_session)
    interview = next(f.event_id for f in facts if f.kind == "schedule")
    food = next(f.event_id for f in facts if f.kind == "preference")
    assert [f.version for f in facts] == [1, 1]

    # 125: 날짜만 정정, 시각 승계
    r125 = _run(db_session, _chat(125, "그 면접 21일로 바뀌었어. 시간은 그대로야.", "2026-10-15T21:00:00+09:00"), "예", _llm_json([
        _raw(action="correct", kind="schedule", content="사용자는 10월 21일 오후 2시에 피치회사 면접이 있음", event_key="interview:피치회사",
             target_event_id=interview, changed_fields=["event_date"], event_date="2026-10-21"),
    ]))
    assert r125.applied == [f"correct event {interview} -> applied v2 2026-10-21 14:00:00 scheduled"]

    # 130: 취소
    r130 = _run(db_session, _chat(130, "면접 취소됐어.", "2026-10-16T22:00:00+09:00"), "예", _llm_json([
        _raw(action="cancel", kind="schedule", content="사용자의 10월 21일 오후 2시 피치회사 면접은 취소됨", event_key="interview:피치회사", target_event_id=interview),
    ]))
    assert r130.applied[0].endswith("applied v3 2026-10-21 14:00:00 cancelled")

    # 171: 저장할 것 없음(게이트 아니오)
    r171 = _run(db_session, _chat(171, "오늘 우울해서 빵 샀어", "2026-10-17T19:00:00+09:00"), "아니오", None)
    assert r171.report.stage == "gate" and r171.applied == []

    # 140: 사건 단위 삭제
    r140 = _run(db_session, _chat(140, "매운 음식 얘기는 잊어줘.", "2026-10-18T10:00:00+09:00"), "예", _llm_json([
        _raw(action="delete", kind="preference", content="삭제", event_key="food:매운음식", target_event_id=food, confidence=0.95),
    ]))
    assert r140.applied == [f"delete event {food} -> deleted"]

    final = _active(db_session)
    assert [(f.event_id, f.version, f.event_state, f.event_date, f.event_time) for f in final] == [
        (interview, 3, "cancelled", date(2026, 10, 21), time(14, 0))
    ]
    history = service.get_event_history(db_session, interview, USER_A, CHAR_1)
    assert [v.version_status for v in history.versions] == ["superseded", "superseded", "current"]


def test_same_message_twice_does_not_add_events(db_session: Session) -> None:
    body = _chat(101, "나 판교에서 일해", "2026-10-12T20:00:00+09:00")
    first = _run(db_session, body, "예", _llm_json([_raw()]))
    assert first.skipped is None and len(_active(db_session)) == 1

    second = _run(db_session, body, "예", _llm_json([_raw()]))

    assert second.skipped == "already_processed" and second.report is None
    assert len(_active(db_session)) == 1


def test_message_that_deleted_an_event_counts_as_processed(db_session: Session) -> None:
    created = _run(db_session, _chat(101, "나 판교에서 일해", "2026-10-12T20:00:00+09:00"), "예", _llm_json([_raw()]))
    event_id = int(created.applied[0].rsplit(" ", 1)[1])
    _run(db_session, _chat(140, "회사 얘기 잊어줘", "2026-10-18T10:00:00+09:00"), "예", _llm_json([
        _raw(action="delete", kind="fact", content="삭제", target_event_id=event_id, confidence=0.95),
    ]))
    assert _active(db_session) == []

    assert already_processed(db_session, USER_A, CHAR_1, 140) is True
    assert already_processed(db_session, USER_A, CHAR_1, 141) is False


def test_extraction_failure_is_swallowed_and_recorded(db_session: Session) -> None:
    given = extraction_input_from_chat(_chat(130, "면접 취소됐어", "2026-10-16T22:00:00+09:00"))
    failing_gate = FakeLlm(MemoryLlmError("timeout", elapsed_ms=25_000, model="gate"))

    result = asyncio.run(run_after_reply(given, session=db_session, gate_llm=failing_gate, extract_llm=FakeLlm(), embedder=None))

    assert result.error == "MEMORY_EXTRACTION_UNAVAILABLE" and result.applied == []


def test_rejected_candidate_does_not_block_the_others(db_session: Session) -> None:
    # 지운 사건을 가리키는 delete는 보여 준 목록에 없어 추출 검증이 거부한다. 같은 응답의 새 사실은 그대로 저장돼야 한다.
    created = _run(db_session, _chat(101, "나 판교에서 일해", "2026-10-12T20:00:00+09:00"), "예", _llm_json([_raw()]))
    event_id = int(created.applied[0].rsplit(" ", 1)[1])
    service.delete_event(db_session, event_id, USER_A, CHAR_1, 102)

    result = _run(db_session, _chat(150, "고양이 키워", "2026-10-19T10:00:00+09:00"), "예", _llm_json([
        _raw(action="delete", kind="fact", content="삭제", target_event_id=event_id, confidence=0.95),
        _raw(content="사용자는 고양이를 키움", event_key="pet:고양이"),
    ]))

    assert result.error is None
    assert len(result.report.rejected) == 1 and result.applied == [f"create -> event {_active(db_session)[0].event_id}"]


def test_held_delete_is_skipped_not_applied(db_session: Session) -> None:
    created = _run(db_session, _chat(101, "나 판교에서 일해", "2026-10-12T20:00:00+09:00"), "예", _llm_json([_raw()]))
    event_id = int(created.applied[0].rsplit(" ", 1)[1])

    result = _run(db_session, _chat(140, "그거 잊어줘", "2026-10-18T10:00:00+09:00"), "예", _llm_json([
        _raw(action="delete", kind="fact", content="삭제", target_event_id=event_id, confidence=0.5),
    ]))

    assert result.applied[0].startswith(f"delete event {event_id} skipped (held)")
    assert len(_active(db_session)) == 1
