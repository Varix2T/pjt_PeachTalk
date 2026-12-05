import json
from contextlib import asynccontextmanager, nullcontext
from datetime import datetime
from types import SimpleNamespace
from unittest.mock import AsyncMock, Mock
from zoneinfo import ZoneInfo

import pytest
from fastapi.testclient import TestClient

from app.guardrail.schemas import DETECTION_NOTICE, GuardrailResult
from app.guardrail.service import get_guardrail_service
from app.memory.schemas import MemoryFact, ProactiveCheck
from app.persona import proactive_router
from app.persona.chat_service import get_chat_generator
from main import app


@pytest.mark.parametrize("protocol", ["openai", "responses"])
def test_proactive_uses_own_schema_and_keeps_chat_schema(monkeypatch, protocol):
    import asyncio
    import httpx
    from app.persona import chat_service
    from app.persona.chat_emotion import CHAT_ANSWER_SCHEMA
    from app.persona.runtime import PersonaRuntime

    config = PersonaRuntime(_env_file=None, gms_protocol=protocol,
        gms_api_key="test-key", gms_chat_url="https://example.test/model", gms_model="test")
    monkeypatch.setattr(chat_service, "get_persona_runtime", lambda: config)
    generator = proactive_router.get_proactive_generator()
    reply = {"result": "MESSAGE", "message": {"text": "좋은 아침!", "emotion": "happy"}}

    def respond(request):
        payload = json.loads(request.content)
        schema_format = (payload["text"]["format"] if protocol == "responses"
                         else payload["response_format"]["json_schema"])
        schema = schema_format["schema"]
        assert schema_format["strict"] is True
        assert set(schema["required"]) == {"result", "message"}
        assert schema["properties"]["result"]["enum"] == ["MESSAGE"]
        assert schema["properties"]["message"] == CHAT_ANSWER_SCHEMA
        if protocol == "responses":
            data = {"status": "completed", "output": [{"type": "message", "role": "assistant",
                "content": [{"type": "output_text", "text": json.dumps(reply)}]}]}
        else:
            data = {"choices": [{"message": {"content": json.dumps(reply)}, "finish_reason": "stop"}]}
        return httpx.Response(200, json=data)

    generator.transport = httpx.MockTransport(respond)
    result = asyncio.run(generator.generate_result([{"role": "user", "content": "hello"}]))
    assert proactive_router.model_response.validate_json(result.text).model_dump() == reply
    assert get_chat_generator().response_schema == CHAT_ANSWER_SCHEMA


@pytest.fixture
def setup_proactive(monkeypatch):
    @asynccontextmanager
    async def connection():
        yield

    generator = SimpleNamespace(
        settings=SimpleNamespace(chat_timeout_seconds=25, tz=ZoneInfo("Asia/Seoul")),
        connection=connection,
        generate_result=AsyncMock(return_value=SimpleNamespace(text=json.dumps({
            "result": "MESSAGE", "message": {"text": "면접 준비는 좀 어때?", "emotion": "worried"},
        }))),
    )
    guardrail = Mock()
    guardrail.check_output.return_value = GuardrailResult(blocked=False, reason=None)
    memory = Mock(return_value=ProactiveCheck(
        status="ready", user_id=1, character_id=2, unfinished_jobs=False,
        pending_review=False, checked_at=datetime.now(ZoneInfo("Asia/Seoul")),
    ))
    session = object()
    monkeypatch.setattr(proactive_router, "get_engine", lambda: None)
    monkeypatch.setattr(proactive_router, "Session", lambda _: nullcontext(session))
    monkeypatch.setattr(proactive_router, "check_proactive", memory)
    monkeypatch.setitem(app.dependency_overrides, proactive_router.get_proactive_generator, lambda: generator)
    monkeypatch.setitem(app.dependency_overrides, get_guardrail_service, lambda: guardrail)
    body = {
        "userId": 1, "characterId": 2,
        "history": [{"id": 3, "role": "user", "text": "면접이 걱정돼.", "createdAt": "2026-11-10T09:00:00+09:00"}],
        "persona": {"name": "아야", "profile": "팬과 일상을 이야기하는 캐릭터", "version": 1},
        "trigger": {"type": "IDLE", "idleHours": 0},
    }
    return body, generator, guardrail, memory


def test_idle_message_checks_only_output(setup_proactive):
    body, generator, guardrail, memory = setup_proactive
    response = TestClient(app).post("/proactive", json=body)

    assert response.status_code == 200
    assert response.json() == {"result": "MESSAGE", "message": {"text": "면접 준비는 좀 어때?", "emotion": "worried"}}
    assert memory.call_args.kwargs["version_id"] is None
    assert "면접이 걱정돼." in generator.generate_result.await_args.args[0][-1]["content"]
    guardrail.check_input.assert_not_called()
    assert guardrail.check_output.call_args.args[0].text == "면접 준비는 좀 어때?"


def test_schedule_passes_version_and_uses_daily_topic_for_stale_plan(setup_proactive):
    body, generator, guardrail, memory = setup_proactive
    body["trigger"] = {"type": "SCHEDULE", "eventId": 8, "versionId": 9}
    memory.return_value = memory.return_value.model_copy(update={"status": "stale", "reason": "일정 취소"})

    response = TestClient(app).post("/proactive", json=body)

    assert response.json()["result"] == "MESSAGE"
    assert memory.call_args.kwargs["version_id"] == 9
    generator.generate_result.assert_awaited_once()
    guardrail.check_output.assert_called_once()


@pytest.mark.parametrize("status", ["hold", "unavailable", "stale"])
def test_unusable_memory_generates_without_memory_or_history(setup_proactive, status):
    body, generator, _, memory = setup_proactive
    memory.return_value = memory.return_value.model_copy(update={"status": status, "unfinished_jobs": True})

    assert TestClient(app).post("/proactive", json=body).json()["result"] == "MESSAGE"
    prompt = generator.generate_result.await_args.args[0][-1]["content"]
    data = json.loads(prompt.split("\n", 1)[1])
    assert data["scheduled_events"] == []
    assert data["history"] == []


def test_schedule_prompt_uses_only_requested_event_version(setup_proactive):
    body, generator, _, memory = setup_proactive
    body["trigger"] = {"type": "SCHEDULE", "eventId": 8, "versionId": 9}
    scheduled = MemoryFact(
        event_id=8, version_id=9, version=1, kind="schedule", content="면접",
        event_date="2026-11-10", event_state="scheduled", source_message_id=3,
    )
    other = scheduled.model_copy(update={"event_id": 10, "version_id": 11, "content": "시험"})
    memory.return_value = memory.return_value.model_copy(update={"facts": [scheduled, other]})

    assert TestClient(app).post("/proactive", json=body).json()["result"] == "MESSAGE"
    prompt = generator.generate_result.await_args.args[0][-1]["content"]
    facts = json.loads(prompt.split("\n", 1)[1])["scheduled_events"]
    assert [fact["content"] for fact in facts] == ["면접"]

    memory.return_value = memory.return_value.model_copy(update={"facts": [other]})
    assert TestClient(app).post("/proactive", json=body).json()["result"] == "MESSAGE"
    assert generator.generate_result.await_count == 2


def test_model_skip_is_retried_as_daily_message(setup_proactive):
    body, generator, guardrail, _ = setup_proactive
    generator.generate_result.side_effect = [
        SimpleNamespace(text='{"result":"SKIP","reason":"이어갈 화제 없음"}'),
        SimpleNamespace(text='{"result":"MESSAGE","message":{"text":"밥 먹었어?","emotion":"neutral"}}'),
    ]
    response = TestClient(app).post("/proactive", json=body)
    assert response.json()["message"]["text"] == "밥 먹었어?"
    assert generator.generate_result.await_count == 2
    guardrail.check_output.assert_called_once()


def test_repeated_model_skip_returns_upstream_error(setup_proactive):
    body, generator, guardrail, _ = setup_proactive
    generator.generate_result.return_value.text = '{"result":"SKIP","reason":"이어갈 화제 없음"}'
    response = TestClient(app).post("/proactive", json=body)
    assert response.status_code == 502
    assert response.json()["code"] == "PERSONA_UPSTREAM_ERROR"
    guardrail.check_output.assert_not_called()


def test_empty_memory_and_history_require_daily_message(setup_proactive):
    body, generator, _, _ = setup_proactive
    body["history"] = []
    response = TestClient(app).post("/proactive", json=body)
    assert response.json()["result"] == "MESSAGE"
    system = generator.generate_result.await_args.args[0][0]["content"]
    assert "장기기억·이력이 비어 있어도 캐릭터의 취향·기분·소소한 일상에서 구체적인 소재 하나를 골라" in system


def test_output_guardrail_returns_blocked(setup_proactive):
    body, _, guardrail, _ = setup_proactive
    guardrail.check_output.return_value = GuardrailResult(blocked=True, reason="차단", message=DETECTION_NOTICE)

    assert TestClient(app).post("/proactive", json=body).json() == {
        "result": "BLOCKED", "blocked": {"stage": "OUTPUT", "code": "CONTENT_BLOCKED", "message": DETECTION_NOTICE},
    }


def test_invalid_history_uses_shared_422_contract(setup_proactive):
    body, _, _, memory = setup_proactive
    body["history"] = [{**body["history"][0], "id": index} for index in range(1, 42)]

    response = TestClient(app).post("/proactive", json=body)

    assert response.status_code == 422
    assert response.json()["code"] == "VALIDATION_ERROR"
    memory.assert_not_called()

def test_missing_memory_database_still_generates_daily_message(setup_proactive, monkeypatch):
    from app.core.errors import AppError

    body, generator, _, _ = setup_proactive
    monkeypatch.setattr(proactive_router, "_check_memory",
        Mock(side_effect=AppError("DB_NOT_CONFIGURED", "DB 설정 없음", 503)))
    response = TestClient(app).post("/proactive", json=body)
    assert response.json()["result"] == "MESSAGE"
    data = json.loads(generator.generate_result.await_args.args[0][-1]["content"].split("\n", 1)[1])
    assert data["scheduled_events"] == []
    assert data["history"] == []
