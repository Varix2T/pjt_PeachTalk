import asyncio
import json
import httpx
import pytest
from pydantic import SecretStr
from app.persona.gms import GmsReplyGenerator
from app.persona.runtime import PersonaRuntime

def config(**extra):
    return PersonaRuntime(_env_file=None, gms_api_key=SecretStr("test-key"),
        gms_chat_url="https://example.invalid/responses", gms_model="test-model",
        gms_protocol="responses", **extra)

def completed(text="hello"):
    return {"status":"completed","model":"test-model","output":[
        {"type":"message","role":"assistant","status":"completed",
         "content":[{"type":"output_text","text":text}]}],
        "usage":{"input_tokens":10,"output_tokens":2}}

def sse(events):
    return "".join("data: "+json.dumps(e)+"\n\n" for e in events)

def test_connection_is_reused_for_session_and_closed_afterwards():
    seen=[]
    def handle(request):
        seen.append(request)
        return httpx.Response(200,json=completed())
    generator=GmsReplyGenerator(config(),transport=httpx.MockTransport(handle))
    async def run():
        async with generator.connection():
            client=generator._http_client
            await generator.generate_result([])
            await generator.generate_result([])
            assert generator._http_client is client
            assert not client.is_closed
        assert client.is_closed
        assert generator._http_client is None
    asyncio.run(run())
    assert len(seen)==2

def test_external_client_is_not_closed_by_generator():
    async def run():
        async with httpx.AsyncClient(transport=httpx.MockTransport(
                lambda request:httpx.Response(200,json=completed()))) as client:
            generator=GmsReplyGenerator(config(),client=client)
            await generator.generate_result([])
            assert not client.is_closed
    asyncio.run(run())

def test_optional_generation_settings_do_not_change_input_or_history():
    messages=[{"role":"system","content":"full profile"}]+[
        {"role":"user" if i%2==0 else "assistant","content":str(i)} for i in range(40)]
    generator=GmsReplyGenerator(config(gms_reasoning_effort="none",
        gms_text_verbosity="low",gms_max_output_tokens=256))
    data=generator._payload(messages)
    assert data["input"] is messages and len(data["input"])==41
    assert "reasoning" not in data
    assert "text" not in data
    assert "max_output_tokens" not in data

def test_stream_returns_completed_reply_and_displays_deltas():
    seen=[]
    def handle(request):
        assert json.loads(request.content)["stream"] is True
        return httpx.Response(200,headers={"Content-Type":"text/event-stream"},content=sse([
            {"type":"response.created"},
            {"type":"response.output_text.delta","delta":"hel"},
            {"type":"response.output_text.delta","delta":"lo"},
            {"type":"response.completed","response":completed()}]))
    generator=GmsReplyGenerator(config(),transport=httpx.MockTransport(handle))
    result=asyncio.run(generator.stream_result([],seen.append))
    assert seen==["hel","lo"]
    assert result.text=="hello" and result.prompt_tokens==10

@pytest.mark.parametrize("ending",[
    [],[{"type":"response.incomplete"}],[{"type":"response.failed"}],
])
def test_partial_stream_never_returns_success(ending):
    generator=GmsReplyGenerator(config(),transport=httpx.MockTransport(
        lambda request:httpx.Response(200,content=sse([
            {"type":"response.output_text.delta","delta":"partial"},*ending]))))
    with pytest.raises(ValueError):
        asyncio.run(generator.stream_result([],lambda text:None))

@pytest.mark.parametrize("status", [401, 429, 502])
def test_http_failure_is_propagated_without_retry(status):
    calls = []
    def handle(request):
        calls.append(request)
        return httpx.Response(status, text="provider failure")
    generator = GmsReplyGenerator(config(), transport=httpx.MockTransport(handle))
    with pytest.raises(httpx.HTTPStatusError) as error:
        asyncio.run(generator.generate_result([]))
    assert error.value.response.status_code == status
    assert len(calls) == 1
    assert not hasattr(error.value, "diagnostic_raw")

@pytest.mark.parametrize("raw,reason", [
    (completed(""), "invalid_response"),
    ({"status": "incomplete", "incomplete_details": {"reason": "max_output_tokens"}}, "output_limit"),
    ({"status": "completed", "output": [{"type": "message", "role": "assistant", "content": [{"type": "refusal"}]}]}, "model_refusal"),
])
def test_invalid_or_unfinished_answer_is_not_success(raw, reason):
    from app.persona.gms_errors import GmsResponseError
    generator = GmsReplyGenerator(config(), transport=httpx.MockTransport(
        lambda request: httpx.Response(200, json=raw)))
    with pytest.raises(GmsResponseError) as error:
        asyncio.run(generator.generate_result([]))
    assert error.value.reason == reason

def test_chat_completions_uses_messages_and_bearer_auth():
    messages = [{"role": "user", "content": "hello"}]
    def handle(request):
        payload = json.loads(request.content)
        assert payload["messages"] == messages
        assert "input" not in payload
        assert request.headers["Authorization"] == "Bearer test-key"
        return httpx.Response(200, json={"model": "test-model", "choices": [
            {"message": {"content": "answer"}, "finish_reason": "stop"}]})
    settings = config().model_copy(update={"gms_protocol": "openai"})
    generator = GmsReplyGenerator(settings, transport=httpx.MockTransport(handle))
    assert asyncio.run(generator.generate(messages)) == "answer"

def test_missing_key_does_not_call_provider():
    from app.persona.gms_errors import ModelNotConfiguredError
    def handle(request):
        raise AssertionError("missing configuration must not send a request")
    settings = config().model_copy(update={"gms_api_key": None})
    generator = GmsReplyGenerator(settings, transport=httpx.MockTransport(handle))
    with pytest.raises(ModelNotConfiguredError):
        asyncio.run(generator.generate([]))
