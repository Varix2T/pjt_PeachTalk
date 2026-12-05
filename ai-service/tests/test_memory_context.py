"""답변 전 기억 조회 깔때기 테스트 (S15P31C109-149, 임베딩 없는 기본 경로). 실제 개발 DB를 쓰고 끝나면 되돌린다.

기준 시각을 2026-10-17 19:00 KST로 고정한다(시간 창: 10-16 ~ 10-24). 14건 사례(_fourteen)로 지름길 밖 경로,
일정 우선·슬롯 2개, 예산·잘림을 본다. 순수 함수(우선순위·예산)는 DB 없이 따로 본다.
"""

from collections.abc import Iterator
from datetime import date, datetime, time, timedelta, timezone

import pytest
from fastapi.testclient import TestClient
from sqlalchemy import create_engine
from sqlalchemy.orm import Session

from app.core.db import get_session
from app.memory import context, service
from app.memory.context import Candidate, apply_budget, get_context, in_time_window, prioritize
from app.memory.schemas import ContextRequest, MemoryEventChange, MemoryEventCreate, MemoryFact
from main import app

KST = timezone(timedelta(hours=9))
NOW = datetime(2026, 10, 17, 19, 0, tzinfo=KST)
TODAY = date(2026, 10, 17)
USER_A = 990_001
USER_B = 990_002
CHAR_1 = 990_101
CHAR_2 = 990_102


def _create(session: Session, content: str, kind: str = "fact", message_id: int = 101, user_id: int = USER_A, character_id: int = CHAR_1, **extra) -> int:
    request = MemoryEventCreate(
        user_id=user_id, character_id=character_id, source_message_id=message_id, kind=kind, event_key=kind, content=content, **extra
    )
    return service.create_event(session, request).event_id


def _schedule(session: Session, content: str, day: date, at: time | None = None, message_id: int = 101, **owner) -> int:
    return _create(session, content, "schedule", message_id, event_date=day, event_time=at, **owner)


def _request(query: str | None = "오늘 뭐 먹을까?", **budget) -> ContextRequest:
    return ContextRequest(user_id=USER_A, character_id=CHAR_1, query=query, **budget)


def _fourteen(session: Session) -> dict[str, int]:
    """14건: 시간 창 일정 3(10-16 어제, 10-18 내일 14:00, 10-23), 창 밖 일정 2(10-30, 10-10), 취소 일정 1(10-19), 사실·취향 8.
    message_id가 클수록 최근 언급이다."""
    ids = {
        "past_yesterday": _schedule(session, "10월 16일 치과 예약", date(2026, 10, 16), message_id=110),
        "tomorrow": _schedule(session, "10월 18일 오후 2시 피치회사 면접", date(2026, 10, 18), time(14, 0), message_id=111),
        "next_week": _schedule(session, "10월 23일 부산 여행", date(2026, 10, 23), message_id=112),
        "far": _schedule(session, "10월 30일 콘서트", date(2026, 10, 30), message_id=113),
        "old": _schedule(session, "10월 10일 발표", date(2026, 10, 10), message_id=114),
        "cancelled": _schedule(session, "10월 19일 오후 3시 스터디", date(2026, 10, 19), time(15, 0), message_id=115),
    }
    service.apply_change(session, ids["cancelled"], MemoryEventChange(user_id=USER_A, character_id=CHAR_1, action="cancel", source_message_id=116))
    for i, content in enumerate([
        "매운 음식은 잘 못 먹지만 순한 로제 떡볶이는 좋아함", "판교에서 근무함", "고양이 두 마리를 키움", "아침형 인간임",
        "피아노를 배우는 중임", "부산 출신임", "커피는 아이스 아메리카노만 마심", "2026년 10월 하순에 요즘 계속 우울하다고 말함",
    ]):
        ids[f"fact{i}"] = _create(session, content, "preference" if i == 0 else "fact", message_id=120 + i)
    assert len(service.list_active_events(session, USER_A, CHAR_1).facts) == 14
    return ids


# --- 순수 함수 --------------------------------------------------------------------------


def _fact(event_id: int, kind: str = "fact", content: str = "x", day: date | None = None, at: time | None = None, state: str | None = None, pending: bool = False) -> MemoryFact:
    if kind == "schedule":
        state = state or "scheduled"
    return MemoryFact(event_id=event_id, version_id=event_id, version=1, kind=kind, content=content, event_date=day, event_time=at, event_state=state, source_message_id=1, pending_review=pending)


@pytest.mark.parametrize(
    ("day", "state", "expected"),
    [
        (date(2026, 10, 16), "scheduled", True),   # 어제(지난 1일)
        (date(2026, 10, 15), "scheduled", False),  # 그제
        (date(2026, 10, 17), "scheduled", True),   # 오늘
        (date(2026, 10, 24), "scheduled", True),   # +7일
        (date(2026, 10, 25), "scheduled", False),  # +8일
        (date(2026, 10, 18), "cancelled", False),  # 취소는 창에서 제외
        (date(2026, 10, 18), "done", False),
    ],
)
def test_time_window_compares_dates_only(day: date, state: str, expected: bool) -> None:
    assert in_time_window(_fact(1, "schedule", day=day, state=state), TODAY) is expected
    assert in_time_window(_fact(2, "preference"), TODAY) is False


def test_window_uses_service_timezone_date() -> None:
    # 10-17 23:30 KST는 UTC로는 10-17 14:30. 어느 쪽이든 서비스 시간대 날짜(10-17)를 써야 한다.
    assert context.today_in_service_tz(datetime(2026, 10, 17, 14, 30, tzinfo=timezone.utc)) == TODAY
    assert context.today_in_service_tz(datetime(2026, 10, 18, 0, 10, tzinfo=KST)) == date(2026, 10, 18)


def test_prioritize_pending_then_two_nearest_schedules_then_recent_mentions() -> None:
    candidates = [
        Candidate(_fact(1, "fact", "오래된 사실"), last_source_message_id=10, in_window=False),
        Candidate(_fact(2, "schedule", "모레", day=date(2026, 10, 19)), 20, True),
        Candidate(_fact(3, "schedule", "내일", day=date(2026, 10, 18)), 21, True),
        Candidate(_fact(4, "schedule", "어제", day=date(2026, 10, 16)), 22, True),
        Candidate(_fact(5, "fact", "최근 사실"), 90, False),
        Candidate(_fact(6, "fact", "보류 중", pending=True), 5, False),
        Candidate(_fact(7, "schedule", "오늘", day=date(2026, 10, 17)), 23, True),
    ]

    ordered = [f.event_id for f in prioritize(candidates, TODAY)]

    # 보류(6) → 창 가까운 순 2건: 오늘(7, 거리 0) → 어제(4)·내일(3)은 거리 1로 같아 날짜 이른 어제. 내일(3)은 슬롯 밖으로 밀려 나머지로 간다
    assert ordered[:3] == [6, 7, 4]
    # 나머지는 최근 언급순: 5(90) → 3(21)·2(20)·1(10)
    assert ordered[3:] == [5, 3, 2, 1]


def _four_window_schedules() -> list[Candidate]:
    """시간 창 안 일정 4건(내일~나흘 뒤). 의미 검색에 걸리지 않아 거리가 없다."""
    return [Candidate(_fact(100 + n, "schedule", f"일정 {n}", day=date(2026, 10, 17 + n)), 50 + n, True) for n in range(1, 5)]


def test_window_schedules_beyond_two_slots_never_push_out_semantic_hits() -> None:
    # -370: 우선 자리는 2건뿐이고, 나머지 창 안 일정은 거리순 줄의 맨 뒤에 선다. 예산이 차면 빠지는 것은 그 일정이다.
    hits = [Candidate(_fact(n, content=f"관련 기억 {n}"), n, False, distance=0.30 + n / 100) for n in range(1, 9)]  # 의미 검색 8건

    ordered = prioritize(hits + _four_window_schedules(), TODAY)
    chosen, truncated = apply_budget(ordered, max_items=10, max_chars=1500)
    got = [f.event_id for f in chosen]

    assert got[:2] == [101, 102]                       # 가까운 일정 2건이 우선 자리
    assert got[2:] == [1, 2, 3, 4, 5, 6, 7, 8]         # 의미 검색 8건은 하나도 밀려나지 않는다
    assert 103 not in got and 104 not in got and truncated is True  # 자리가 없으면 나머지 일정이 빠진다


def test_window_schedules_beyond_two_slots_fill_leftover_budget() -> None:
    # -370: 자리가 남으면 창 안 일정은 전부 들어간다. "앞으로 일주일 일정이 뭐였지?"는 일정과 뜻이 가깝지 않아(거리 0.78~0.85)
    # 의미 검색으로는 일정이 다 잡히지 않는다. 이 동작이 그 질문을 받친다(eval/results/window-schedule-slots-2026-11-12.md).
    hits = [Candidate(_fact(n, content=f"관련 기억 {n}"), n, False, distance=0.30 + n / 100) for n in range(1, 4)]  # 의미 검색 3건

    chosen, truncated = apply_budget(prioritize(hits + _four_window_schedules(), TODAY), max_items=10, max_chars=1500)

    # 우선 2건 → 거리순 3건 → 남은 일정. 남은 일정끼리는 날짜순이 아니라 최근 언급순(104가 더 나중에 말한 것)이다
    assert [f.event_id for f in chosen] == [101, 102, 1, 2, 3, 104, 103]
    assert truncated is False


def test_apply_budget_skips_whole_facts_and_flags_truncation() -> None:
    facts = [_fact(1, content="가" * 600), _fact(2, content="나" * 600), _fact(3, content="다" * 200), _fact(4, content="라" * 500)]

    chosen, truncated = apply_budget(facts, max_items=10, max_chars=1500)

    assert [f.event_id for f in chosen] == [1, 2, 3]  # 4(500자)는 넣으면 1,900자라 통째로 빠진다. 문장을 자르지 않는다
    assert truncated is True
    chosen, truncated = apply_budget(facts[:2], max_items=1, max_chars=8000)
    assert [f.event_id for f in chosen] == [1] and truncated is True
    chosen, truncated = apply_budget(facts[:2], max_items=2, max_chars=8000)
    assert len(chosen) == 2 and truncated is False


# --- DB 조회 ------------------------------------------------------------------------------


def test_no_memory_is_empty_not_unavailable(db_session: Session) -> None:
    result = get_context(db_session, _request(), NOW)

    assert result.status == "empty" and result.facts == [] and result.truncated is False and result.message is None


def test_db_down_is_unavailable_with_reason() -> None:
    engine = create_engine("postgresql+psycopg://x:x@127.0.0.1:1/x", connect_args={"connect_timeout": 3})
    with Session(engine) as session:
        result = get_context(session, _request(), NOW)

    assert result.status == "unavailable" and result.facts == []
    assert "DB" in (result.message or "")


def test_shortcut_returns_everything_in_priority_order(db_session: Session) -> None:
    food = _create(db_session, "매운 음식은 잘 못 먹지만 순한 로제 떡볶이는 좋아함", "preference", 101)
    interview = _schedule(db_session, "10월 19일 오후 2시 피치회사 면접", date(2026, 10, 19), time(14, 0), message_id=101)
    work = _create(db_session, "판교에서 근무함", "fact", 130)

    result = get_context(db_session, _request("면접 끝나고 뭐 먹을까?"), NOW)

    assert result.status == "ok" and result.truncated is False
    assert [f.event_id for f in result.facts] == [interview, work, food]  # 창 일정 → 최근 언급순(130 → 101, 같은 메시지면 사건 id 큰 것)
    assert result.facts[0].event_state == "scheduled" and result.facts[0].event_time == time(14, 0)


def test_isolated_by_user_and_character(db_session: Session) -> None:
    _create(db_session, "A의 사실", "fact", 101)
    _create(db_session, "B의 사실", "fact", 101, user_id=USER_B)
    _create(db_session, "다른 캐릭터의 사실", "fact", 101, character_id=CHAR_2)

    result = get_context(db_session, _request(), NOW)

    assert [f.content for f in result.facts] == ["A의 사실"]


def test_deleted_and_superseded_are_excluded_cancelled_is_kept_with_state(db_session: Session) -> None:
    interview = _schedule(db_session, "10월 19일 오후 2시 피치회사 면접", date(2026, 10, 19), time(14, 0), message_id=101)
    food = _create(db_session, "매운 음식을 잘 못 먹음", "preference", 101)
    service.apply_change(db_session, interview, MemoryEventChange(user_id=USER_A, character_id=CHAR_1, action="correct", content="10월 21일 오후 2시 피치회사 면접", changed_fields=["event_date"], event_date=date(2026, 10, 21), source_message_id=125))
    service.apply_change(db_session, interview, MemoryEventChange(user_id=USER_A, character_id=CHAR_1, action="cancel", source_message_id=130))
    service.delete_event(db_session, food, USER_A, CHAR_1, 140)

    result = get_context(db_session, _request("나 면접 취소했었나?"), NOW)

    assert [(f.event_id, f.version, f.event_state, f.event_date) for f in result.facts] == [(interview, 3, "cancelled", date(2026, 10, 21))]


def test_pending_review_flag_comes_first(db_session: Session) -> None:
    _schedule(db_session, "10월 18일 면접", date(2026, 10, 18), message_id=101)
    food = _create(db_session, "매운 음식을 잘 못 먹음", "preference", 102)
    service.apply_change(db_session, food, MemoryEventChange(user_id=USER_A, character_id=CHAR_1, action="correct", content="바뀜", source_message_id=120, needs_review=True, review_reason="대상 불명"))

    result = get_context(db_session, _request(), NOW)

    assert result.facts[0].event_id == food and result.facts[0].pending_review is True
    assert result.facts[0].content == "매운 음식을 잘 못 먹음"  # 보류라 내용은 옛 버전 그대로


def test_fourteen_cases_beyond_shortcut_prefer_two_window_schedules_then_recent(db_session: Session) -> None:
    ids = _fourteen(db_session)

    result = get_context(db_session, _request(), NOW)

    assert result.status == "ok"
    assert len(result.facts) == 10 and result.truncated is True
    got = [f.event_id for f in result.facts]
    # 창 일정 중 가까운 2건: 어제(10-16, 거리 1)·내일(10-18, 거리 1) → 날짜 이른 어제 먼저. 10-23(거리 6)은 슬롯 밖
    assert got[:2] == [ids["past_yesterday"], ids["tomorrow"]]
    # 나머지는 최근 언급순: fact7(127) ... fact0(120) 8건
    assert got[2:] == [ids[f"fact{i}"] for i in range(7, -1, -1)]
    # 창 밖·취소·오래된 일정과 10-23은 예산 밖으로 밀렸다
    assert not {ids["far"], ids["old"], ids["cancelled"], ids["next_week"]} & set(got)


def test_fourteen_cases_with_bigger_budget_include_rest_by_recent_mention(db_session: Session) -> None:
    ids = _fourteen(db_session)

    result = get_context(db_session, _request(max_items=14, max_chars=8000), NOW)

    assert len(result.facts) == 14 and result.truncated is False
    tail = [f.event_id for f in result.facts][10:]
    # 사실 8건 다음: 취소(116) → 10-10(114) → 10-30(113) → 10-23(112) 최근 언급순
    assert tail == [ids["cancelled"], ids["old"], ids["far"], ids["next_week"]]


def test_char_budget_skips_long_fact_but_keeps_following_short_ones(db_session: Session) -> None:
    long_id = _create(db_session, "긴" * 400, "fact", 130)
    short_id = _create(db_session, "짧음", "fact", 120)

    result = get_context(db_session, _request(max_chars=300), NOW)

    assert [f.event_id for f in result.facts] == [short_id]  # 최근 언급(130)이 먼저지만 300자를 넘어 통째로 빠진다
    assert result.truncated is True


def test_proactive_query_none_returns_only_scheduled_in_window_nearest_first(db_session: Session) -> None:
    ids = _fourteen(db_session)
    food = _create(db_session, "보류 취향", "preference", 150)
    service.apply_change(db_session, food, MemoryEventChange(user_id=USER_A, character_id=CHAR_1, action="correct", content="바뀜", source_message_id=151, needs_review=True, review_reason="대상 불명"))

    result = get_context(db_session, _request(query=None), NOW)

    assert [f.event_id for f in result.facts] == [ids["past_yesterday"], ids["tomorrow"], ids["next_week"]]
    assert all(f.event_state == "scheduled" for f in result.facts)


def test_proactive_without_schedules_is_empty(db_session: Session) -> None:
    _create(db_session, "판교에서 근무함", "fact", 101)

    assert get_context(db_session, _request(query=None), NOW).status == "empty"


# --- HTTP 주소 ----------------------------------------------------------------------------


@pytest.fixture
def client(db_session: Session) -> Iterator[TestClient]:
    app.dependency_overrides[get_session] = lambda: db_session
    try:
        yield TestClient(app)
    finally:
        app.dependency_overrides.pop(get_session, None)


def test_get_context_endpoint_serializes_dates_and_states(client: TestClient, db_session: Session) -> None:
    # 기준 시각 고정이 없어 창 판정은 오늘 기준이다. 창과 무관한 필드(직렬화·상태)만 본다.
    interview = _schedule(db_session, "10월 19일 오후 2시 피치회사 면접", date(2026, 10, 19), time(14, 0), message_id=101)

    response = client.get("/memory/context", params={"user_id": USER_A, "character_id": CHAR_1, "query": "면접 언제지?"})

    assert response.status_code == 200
    data = response.json()
    assert data["status"] == "ok" and data["truncated"] is False
    assert data["facts"][0] == {
        "event_id": interview, "version_id": data["facts"][0]["version_id"], "version": 1, "kind": "schedule",
        "content": "10월 19일 오후 2시 피치회사 면접", "event_date": "2026-10-19", "event_time": "14:00",
        "event_state": "scheduled", "source_message_id": 101, "pending_review": False,
    }


def test_get_context_endpoint_validates_budget(client: TestClient) -> None:
    response = client.get("/memory/context", params={"user_id": USER_A, "character_id": CHAR_1, "max_items": 0})

    assert response.status_code == 422


# --- 의미 검색 연결 (S15P31C109-80) ---------------------------------------------------------
# 가짜 임베딩(글자 2개씩 세기)이라 같은 말이 들어 있으면 가깝다. 실제 모델의 거리·하한은 -82 측정 문서가 다룬다.

from app.core.config import Settings, get_settings  # noqa: E402
from app.memory.context import SHORTCUT_LIMIT  # noqa: E402
from tests.test_memory_embedding import FailingEmbedder, FakeEmbedder  # noqa: E402


class CountingEmbedder(FakeEmbedder):
    def __init__(self) -> None:
        self.calls = 0

    def embed(self, texts: list[str]) -> list[list[float]]:
        self.calls += 1
        return super().embed(texts)


def _create_embedded(session: Session, content: str, kind: str = "fact", message_id: int = 101, **extra) -> int:
    request = MemoryEventCreate(user_id=USER_A, character_id=CHAR_1, source_message_id=message_id, kind=kind, event_key=kind, content=content, **extra)
    return service.create_event(session, request, FakeEmbedder()).event_id


def _eleven_embedded(session: Session) -> dict[str, int]:
    """11건(지름길 밖): 음식 취향 1 + 창 안 일정 1 + 무관한 사실 9. 취향은 가장 오래 전에 말했다(message_id 작음)."""
    ids = {"food": _create_embedded(session, "매운 음식은 잘 못 먹지만 순한 로제 떡볶이는 좋아함", "preference", 101)}
    ids["interview"] = _create_embedded(session, "10월 18일 오후 2시 피치회사 면접", "schedule", 102, event_date=date(2026, 10, 18), event_time=time(14, 0))
    for i, content in enumerate(["고양이 두 마리를 키움", "판교에서 근무함", "아침형 인간임", "피아노를 배우는 중임", "부산 출신임",
                                 "영어 공부를 시작함", "새벽 2시에 잠듦", "주말마다 등산을 감", "동생이 한 명 있음"]):
        ids[f"other{i}"] = _create_embedded(session, content, "fact", 110 + i)
    return ids


def test_semantic_search_brings_related_preference_forward(db_session: Session, monkeypatch: pytest.MonkeyPatch) -> None:
    ids = _eleven_embedded(db_session)
    monkeypatch.setattr(get_settings(), "memory_search_max_distance", 2.0)  # 하한 없이 순서만 본다
    embedder = CountingEmbedder()

    result = get_context(db_session, _request("매운 음식 먹어도 될까?"), NOW, embedder)

    got = [f.event_id for f in result.facts]
    assert got[0] == ids["interview"]  # 시간 창 일정이 먼저
    assert got[1] == ids["food"]  # 그다음 거리순: 가장 오래 전에 말했어도 뜻이 가까운 취향이 앞
    assert embedder.calls == 1  # 질문 임베딩 1회. 저장된 기억은 다시 임베딩하지 않는다
    assert len(got) == 10 and result.truncated is True


def test_distance_floor_drops_unrelated_memories(db_session: Session, monkeypatch: pytest.MonkeyPatch) -> None:
    ids = _eleven_embedded(db_session)
    food_vector, query_vector = FakeEmbedder().embed(["매운 음식은 잘 못 먹지만 순한 로제 떡볶이는 좋아함", "매운 음식 먹어도 될까?"])
    food_distance = 1 - sum(a * b for a, b in zip(food_vector, query_vector))
    monkeypatch.setattr(get_settings(), "memory_search_max_distance", food_distance + 0.01)  # 취향만 통과하는 하한
    monkeypatch.setattr(get_settings(), "memory_search_guarantee", 0)  # 하한만 본다(가까운 N건 보장은 끈다)

    result = get_context(db_session, _request("매운 음식 먹어도 될까?"), NOW, FakeEmbedder())

    assert [f.event_id for f in result.facts] == [ids["interview"], ids["food"]]  # 창 일정 + 가까운 취향. 무관한 9건은 빠짐
    assert result.truncated is False  # 하한으로 뺀 것은 "관련 기억이 빠진 것"이 아니다


def test_guarantee_keeps_nearest_memories_beyond_the_floor(db_session: Session, monkeypatch: pytest.MonkeyPatch) -> None:
    ids = _eleven_embedded(db_session)
    monkeypatch.setattr(get_settings(), "memory_search_max_distance", 0.0)  # 아무것도 통과 못 하는 하한
    query = "매운 음식 먹어도 될까?"
    assert Settings.model_fields["memory_search_guarantee"].default == 3  # -369에서 고른 기본값

    monkeypatch.setattr(get_settings(), "memory_search_guarantee", 0)
    off = get_context(db_session, _request(query), NOW, FakeEmbedder())
    assert [f.event_id for f in off.facts] == [ids["interview"]]  # 끄면(0): 창 일정만

    monkeypatch.setattr(get_settings(), "memory_search_guarantee", 1)
    one = get_context(db_session, _request(query), NOW, FakeEmbedder())
    assert [f.event_id for f in one.facts] == [ids["interview"], ids["food"]]  # 가장 가까운 한 건은 하한 밖이어도 든다

    monkeypatch.setattr(get_settings(), "memory_search_guarantee", 3)
    three = get_context(db_session, _request(query), NOW, FakeEmbedder())
    assert len(three.facts) in (3, 4) and three.facts[1].event_id == ids["food"]  # 가까운 3건(창 일정이 그 안이면 겹친다)

    monkeypatch.setattr(get_settings(), "memory_search_max_distance", 2.0)     # 하한이 넉넉하면 보장은 결과를 바꾸지 않는다
    wide_on = get_context(db_session, _request(query), NOW, FakeEmbedder())
    monkeypatch.setattr(get_settings(), "memory_search_guarantee", 0)
    wide_off = get_context(db_session, _request(query), NOW, FakeEmbedder())
    assert [f.event_id for f in wide_on.facts] == [f.event_id for f in wide_off.facts]


def test_shortcut_never_calls_the_embedder(db_session: Session) -> None:
    for i in range(SHORTCUT_LIMIT):
        _create_embedded(db_session, f"사실 {i}", "fact", 101 + i)
    embedder = CountingEmbedder()

    result = get_context(db_session, _request("아무 질문"), NOW, embedder)

    assert len(result.facts) == SHORTCUT_LIMIT and embedder.calls == 0


def test_embedding_failure_falls_back_to_recent_mentions_not_unavailable(db_session: Session) -> None:
    ids = _eleven_embedded(db_session)

    result = get_context(db_session, _request("매운 음식 먹어도 될까?"), NOW, FailingEmbedder())

    assert result.status == "ok"
    got = [f.event_id for f in result.facts]
    assert got[0] == ids["interview"]
    assert got[1] == ids["other8"] and ids["food"] not in got  # 최근 언급순이라 오래된 취향은 밀린다(-149 임시 정책)


def test_without_embedder_behaves_like_149(db_session: Session) -> None:
    ids = _eleven_embedded(db_session)

    with_none = get_context(db_session, _request("매운 음식 먹어도 될까?"), NOW, None)
    failing = get_context(db_session, _request("매운 음식 먹어도 될까?"), NOW, FailingEmbedder())

    assert [f.event_id for f in with_none.facts] == [f.event_id for f in failing.facts]
    assert with_none.facts[0].event_id == ids["interview"]


def test_pending_and_window_survive_a_tight_floor(db_session: Session, monkeypatch: pytest.MonkeyPatch) -> None:
    ids = _eleven_embedded(db_session)
    service.apply_change(db_session, ids["other3"], MemoryEventChange(user_id=USER_A, character_id=CHAR_1, action="correct", content="바뀜", source_message_id=130, needs_review=True, review_reason="대상 불명"))
    monkeypatch.setattr(get_settings(), "memory_search_max_distance", 0.0)  # 아무것도 통과 못 하는 하한
    monkeypatch.setattr(get_settings(), "memory_search_guarantee", 0)  # 하한만 본다(가까운 N건 보장은 끈다)

    result = get_context(db_session, _request("매운 음식 먹어도 될까?"), NOW, FakeEmbedder())

    assert [f.event_id for f in result.facts] == [ids["other3"], ids["interview"]]  # 보류 → 창 일정. 의미 검색 결과는 0
    assert result.facts[0].pending_review is True


def test_memories_without_vectors_are_reachable_only_through_window_or_pending(db_session: Session, monkeypatch: pytest.MonkeyPatch) -> None:
    # 벡터가 없는 행(임베딩 실패·백필 전)은 의미 검색에 안 잡힌다. 창·보류 갈래로만 나온다(전략 §6.1).
    for i in range(SHORTCUT_LIMIT + 1):
        _create(db_session, f"벡터 없는 사실 {i}", "fact", 101 + i)
    interview = _schedule(db_session, "10월 18일 면접", date(2026, 10, 18), message_id=120)
    monkeypatch.setattr(get_settings(), "memory_search_max_distance", 2.0)

    result = get_context(db_session, _request("아무 질문"), NOW, FakeEmbedder())

    assert [f.event_id for f in result.facts] == [interview]
    assert result.truncated is False


def test_proactive_query_none_does_not_embed(db_session: Session) -> None:
    _eleven_embedded(db_session)
    embedder = CountingEmbedder()

    result = get_context(db_session, _request(query=None), NOW, embedder)

    assert [f.event_date for f in result.facts] == [date(2026, 10, 18)] and embedder.calls == 0
