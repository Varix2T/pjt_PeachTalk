"""기억 저장·조회·변경 API 테스트 (S15P31C109-77, -146에서 v3 열로 맞춤, -78 변경, -147 삭제, -148 보류·충돌 추가). HTTP 요청·응답 모양과 상태 코드를 확인한다.

규칙 자체는 test_memory_service.py에서 확인한다. 여기서는 주소·검증·직렬화·오류 형식을 본다.
실제 개발 DB를 쓰고, 끝나면 되돌린다.
"""

from collections.abc import Iterator
from datetime import datetime

import pytest
from fastapi.testclient import TestClient
from sqlalchemy.orm import Session

from app.core.db import get_session
from app.memory.models import MemoryEvent
from main import app

USER_A = 990_001
USER_B = 990_002
CHAR_1 = 990_101

MESSAGE_101 = [
    {
        "kind": "schedule",
        "event_key": "interview:피치회사",
        "content": "10월 19일 오후 2시 피치회사 면접",
        "event_date": "2026-10-19",
        "event_time": "14:00",
    },
    {"kind": "preference", "event_key": "food:매운음식", "content": "매운 음식을 잘 못 먹음"},
    {"kind": "preference", "event_key": "food:순한로제떡볶이", "content": "순한 로제 떡볶이는 좋아함"},
]


@pytest.fixture
def client(db_session: Session) -> Iterator[TestClient]:
    """API가 테스트용 세션(끝나면 되돌림)을 쓰도록 바꿔 끼운다."""
    app.dependency_overrides[get_session] = lambda: db_session
    try:
        yield TestClient(app)
    finally:
        app.dependency_overrides.pop(get_session, None)


def _post_message_101(client: TestClient, user_id: int = USER_A) -> list[dict]:
    created = []
    for item in MESSAGE_101:
        body = {"user_id": user_id, "character_id": CHAR_1, "source_message_id": 101, **item}
        response = client.post("/memory/events", json=body)
        assert response.status_code == 201, response.json()
        created.append(response.json())
    return created


def test_save_message_101_then_list_three_memories(client: TestClient) -> None:
    created = _post_message_101(client)

    response = client.get("/memory/events", params={"user_id": USER_A, "character_id": CHAR_1})

    assert response.status_code == 200
    body = response.json()
    assert [f["event_id"] for f in body["facts"]] == [c["event_id"] for c in created]
    assert [f["kind"] for f in body["facts"]] == ["schedule", "preference", "preference"]
    # 날짜·시각은 벽시계 값 그대로, 시각은 "HH:MM". 저장 직후 응답과 조회 응답이 같아야 한다.
    assert (created[0]["event_date"], created[0]["event_time"]) == ("2026-10-19", "14:00")
    assert (body["facts"][0]["event_date"], body["facts"][0]["event_time"]) == ("2026-10-19", "14:00")
    assert body["facts"][0]["event_state"] == "scheduled"
    assert (body["facts"][1]["event_date"], body["facts"][1]["event_time"], body["facts"][1]["event_state"]) == (
        None,
        None,
        None,
    )


def test_schedule_without_time_returns_null_time(client: TestClient) -> None:
    body = {
        "user_id": USER_A,
        "character_id": CHAR_1,
        "source_message_id": 102,
        "kind": "schedule",
        "event_key": "trip:부산",
        "content": "10월 25일 부산 여행",
        "event_date": "2026-10-25",
    }

    response = client.post("/memory/events", json=body)

    assert response.status_code == 201, response.json()
    assert response.json()["event_date"] == "2026-10-25"
    assert response.json()["event_time"] is None


def test_other_user_gets_empty_list_not_error(client: TestClient) -> None:
    _post_message_101(client)

    response = client.get("/memory/events", params={"user_id": USER_B, "character_id": CHAR_1})

    assert response.status_code == 200
    assert response.json() == {"user_id": USER_B, "character_id": CHAR_1, "facts": []}


def test_history_of_own_event(client: TestClient) -> None:
    interview = _post_message_101(client)[0]

    response = client.get(
        f"/memory/events/{interview['event_id']}/versions",
        params={"user_id": USER_A, "character_id": CHAR_1},
    )

    assert response.status_code == 200
    body = response.json()
    assert body["pending_review"] is False
    versions = body["versions"]
    assert [(v["version"], v["version_status"], v["event_state"], v["source_message_id"]) for v in versions] == [
        (1, "current", "scheduled", 101)
    ]
    assert (versions[0]["event_date"], versions[0]["event_time"]) == ("2026-10-19", "14:00")
    assert versions[0]["evidence"] is None
    # created_at은 "순간" 값이라 설정 시간대(기본 Asia/Seoul)로 나간다.
    assert datetime.fromisoformat(versions[0]["created_at"]).utcoffset().total_seconds() == 9 * 3600


def test_history_of_someone_elses_event_is_404(client: TestClient) -> None:
    interview = _post_message_101(client)[0]

    response = client.get(
        f"/memory/events/{interview['event_id']}/versions",
        params={"user_id": USER_B, "character_id": CHAR_1},
    )

    assert response.status_code == 404
    assert response.json() == {"code": "MEMORY_EVENT_NOT_FOUND", "message": "기억 사건을 찾을 수 없습니다."}


_BASE = {"user_id": USER_A, "character_id": CHAR_1, "source_message_id": 101}


@pytest.mark.parametrize(
    ("method", "url", "kwargs"),
    [
        # 일정인데 날짜 없음
        ("post", "/memory/events", {"json": {**_BASE, "kind": "schedule", "event_key": "k", "content": "면접"}}),
        # 시각만 있고 날짜 없음
        (
            "post",
            "/memory/events",
            {"json": {**_BASE, "kind": "schedule", "event_key": "k", "content": "면접", "event_time": "14:00"}},
        ),
        # 취향에 날짜를 넣음
        ("post", "/memory/events", {"json": {**_BASE, **MESSAGE_101[1], "event_date": "2026-10-19"}}),
        # 호출 측이 상태를 정하려 함
        ("post", "/memory/events", {"json": {**_BASE, **MESSAGE_101[1], "version_status": "current"}}),
        # v2의 옛 필드 이름
        ("post", "/memory/events", {"json": {**_BASE, **MESSAGE_101[1], "event_at": "2026-10-19T14:00:00+09:00"}}),
        ("get", "/memory/events", {"params": {"user_id": USER_A}}),  # character_id 빠짐
        ("get", "/memory/events", {"params": {"user_id": 0, "character_id": CHAR_1}}),
        ("get", "/memory/events/0/versions", {"params": {"user_id": USER_A, "character_id": CHAR_1}}),
        ("get", "/memory/events/abc/versions", {"params": {"user_id": USER_A, "character_id": CHAR_1}}),
    ],
)
def test_bad_requests_are_422_in_common_format(client: TestClient, method: str, url: str, kwargs: dict) -> None:
    response = getattr(client, method)(url, **kwargs)

    assert response.status_code == 422
    body = response.json()
    assert body["code"] == "VALIDATION_ERROR"
    assert set(body) == {"code", "message"}


# --- 정정·취소·완료 API (S15P31C109-78) ---------------------------------------------


def _change_body(action: str, source_message_id: int, **fields) -> dict:
    return {"user_id": USER_A, "character_id": CHAR_1, "action": action, "source_message_id": source_message_id, **fields}


def test_correct_then_cancel_via_api(client: TestClient) -> None:
    interview_id = _post_message_101(client)[0]["event_id"]

    corrected = client.post(
        f"/memory/events/{interview_id}/changes",
        json=_change_body(
            "correct", 125, content="10월 21일 오후 2시 피치회사 면접", changed_fields=["event_date"], event_date="2026-10-21"
        ),
    )
    assert corrected.status_code == 200, corrected.json()
    assert corrected.json()["outcome"] == "applied"
    assert corrected.json()["fact"]["event_date"] == "2026-10-21"
    assert corrected.json()["fact"]["event_time"] == "14:00"  # 시각은 기존 값 그대로

    cancelled = client.post(f"/memory/events/{interview_id}/changes", json=_change_body("cancel", 130))
    assert cancelled.status_code == 200
    assert cancelled.json()["fact"]["event_state"] == "cancelled"
    assert cancelled.json()["fact"]["version"] == 3

    history = client.get(f"/memory/events/{interview_id}/versions", params={"user_id": USER_A, "character_id": CHAR_1})
    assert [(v["version"], v["version_status"], v["event_state"]) for v in history.json()["versions"]] == [
        (1, "superseded", "scheduled"),
        (2, "superseded", "scheduled"),
        (3, "current", "cancelled"),
    ]


def test_stale_change_is_200_with_outcome(client: TestClient) -> None:
    interview_id = _post_message_101(client)[0]["event_id"]
    client.post(f"/memory/events/{interview_id}/changes", json=_change_body("cancel", 130))

    response = client.post(
        f"/memory/events/{interview_id}/changes",
        json=_change_body("correct", 125, content="10월 21일 피치회사 면접", changed_fields=["event_date"], event_date="2026-10-21"),
    )

    assert response.status_code == 200
    assert response.json()["outcome"] == "stale"
    assert response.json()["fact"]["event_state"] == "cancelled"


def test_cancel_on_preference_is_400(client: TestClient) -> None:
    spicy_id = _post_message_101(client)[1]["event_id"]

    response = client.post(f"/memory/events/{spicy_id}/changes", json=_change_body("cancel", 125))

    assert response.status_code == 400
    assert response.json()["code"] == "MEMORY_CHANGE_NOT_SCHEDULE"


def test_change_on_someone_elses_event_is_404(client: TestClient) -> None:
    interview_id = _post_message_101(client)[0]["event_id"]

    response = client.post(
        f"/memory/events/{interview_id}/changes", json={**_change_body("cancel", 130), "user_id": USER_B}
    )

    assert response.status_code == 404
    assert response.json()["code"] == "MEMORY_EVENT_NOT_FOUND"


@pytest.mark.parametrize(
    "body",
    [
        _change_body("correct", 125),  # correct인데 content 없음
        _change_body("cancel", 130, event_date="2026-10-21"),  # cancel에 날짜
        _change_body("delete", 140),  # 삭제는 -147, 이 주소에서는 받지 않음
        _change_body("correct", 125, content="x", changed_fields=["event_time"], event_time="15:00", target_event_id=1),  # 모르는 필드
        _change_body("correct", 125, content="x", event_date="2026-10-21"),  # 값은 보냈는데 changed_fields에 없음
        _change_body("correct", 125, content="x", changed_fields=["event_date"]),  # 날짜를 바꾼다면서 값이 없음
        _change_body("correct", 125, content="x", changed_fields=["content"]),  # 목록에 넣을 수 없는 항목
        _change_body("correct", 0, content="x"),  # 메시지 ID 0
    ],
)
def test_bad_change_requests_are_422(client: TestClient, body: dict) -> None:
    response = client.post("/memory/events/1/changes", json=body)

    assert response.status_code == 422
    assert response.json()["code"] == "VALIDATION_ERROR"


# --- 삭제 API (S15P31C109-147) ----------------------------------------------------------


def _owner(**extra) -> dict:
    return {"user_id": USER_A, "character_id": CHAR_1, **extra}


def test_delete_then_everything_about_the_event_is_404(client: TestClient) -> None:
    interview_id = _post_message_101(client)[0]["event_id"]

    response = client.delete(f"/memory/events/{interview_id}", params=_owner(source_message_id=140))

    assert response.status_code == 200, response.json()
    body = response.json()
    assert body["outcome"] == "deleted"
    assert body["event_id"] == interview_id
    assert body["versions_cleared"] == 1
    assert body["deleted_at"].endswith("+09:00")  # 설정 시간대로 내보낸다

    listed = client.get("/memory/events", params=_owner()).json()["facts"]
    assert interview_id not in [f["event_id"] for f in listed]
    assert len(listed) == 2
    assert client.get(f"/memory/events/{interview_id}/versions", params=_owner()).status_code == 404
    assert client.delete(f"/memory/events/{interview_id}", params=_owner(source_message_id=140)).status_code == 404
    changed = client.post(
        f"/memory/events/{interview_id}/changes",
        json=_change_body("cancel", 141),
    )
    assert changed.status_code == 404


def test_stale_delete_is_200_with_outcome(client: TestClient) -> None:
    interview_id = _post_message_101(client)[0]["event_id"]
    client.post(f"/memory/events/{interview_id}/changes", json=_change_body("cancel", 145))

    response = client.delete(f"/memory/events/{interview_id}", params=_owner(source_message_id=140))

    assert response.status_code == 200
    assert response.json() == {"outcome": "stale", "event_id": interview_id, "deleted_at": None, "versions_cleared": 0}


def test_delete_someone_elses_event_is_404(client: TestClient) -> None:
    interview_id = _post_message_101(client)[0]["event_id"]

    response = client.delete(
        f"/memory/events/{interview_id}", params={"user_id": USER_B, "character_id": CHAR_1, "source_message_id": 140}
    )

    assert response.status_code == 404
    assert response.json()["code"] == "MEMORY_EVENT_NOT_FOUND"


@pytest.mark.parametrize(
    "params",
    [
        _owner(),  # source_message_id 빠짐
        _owner(source_message_id=0),
        {"user_id": USER_A, "source_message_id": 140},  # character_id 빠짐
    ],
)
def test_bad_delete_requests_are_422(client: TestClient, params: dict) -> None:
    response = client.delete("/memory/events/1", params=params)

    assert response.status_code == 422
    assert response.json()["code"] == "VALIDATION_ERROR"


# --- 보류·충돌 응답 (S15P31C109-148) --------------------------------------------------------


def test_needs_review_returns_held_with_reason(client: TestClient) -> None:
    interview_id = _post_message_101(client)[0]["event_id"]

    response = client.post(
        f"/memory/events/{interview_id}/changes",
        json=_change_body("cancel", 130, needs_review=True, review_reason="어느 면접인지 불분명"),
    )

    assert response.status_code == 200, response.json()
    body = response.json()
    assert body["outcome"] == "held"
    assert body["review_reason"] == "어느 면접인지 불분명"
    assert body["fact"]["version"] == 1
    assert body["fact"]["event_state"] == "scheduled"
    assert body["fact"]["pending_review"] is True

    listed = client.get("/memory/events", params={"user_id": USER_A, "character_id": CHAR_1}).json()["facts"]
    assert next(f for f in listed if f["event_id"] == interview_id)["pending_review"] is True


def test_applied_response_has_no_review_reason(client: TestClient) -> None:
    interview_id = _post_message_101(client)[0]["event_id"]

    body = client.post(f"/memory/events/{interview_id}/changes", json=_change_body("cancel", 130)).json()

    assert body["outcome"] == "applied"
    assert body["review_reason"] is None


def test_conflict_is_409_in_common_format(client: TestClient, db_session: Session) -> None:
    interview_id = _post_message_101(client)[0]["event_id"]
    db_session.get(MemoryEvent, interview_id).last_source_message_id = 130  # 130으로 만든 버전은 없다
    db_session.flush()

    response = client.post(f"/memory/events/{interview_id}/changes", json=_change_body("cancel", 130))

    assert response.status_code == 409
    assert response.json()["code"] == "MEMORY_CHANGE_CONFLICT"
    assert set(response.json()) == {"code", "message"}


def test_needs_review_without_reason_is_422(client: TestClient) -> None:
    response = client.post("/memory/events/1/changes", json=_change_body("cancel", 130, needs_review=True))

    assert response.status_code == 422
    assert response.json()["code"] == "VALIDATION_ERROR"
