import asyncio
import json
import httpx
import pytest
from pydantic import SecretStr
from app.persona.cli_diagnostics import describe_diagnostic, diagnostic_code
from app.persona.cli_errors import GmsResponseError
from app.persona.gms import GmsReplyGenerator
from app.persona.runtime import PersonaRuntime

pytestmark = pytest.mark.usefixtures("allow_cli_guardrail")

def config():
    return PersonaRuntime(_env_file=None, gms_api_key=SecretStr("private-test-key"),
        gms_chat_url="https://example.invalid/responses", gms_model="test",
        gms_protocol="responses")

@pytest.mark.parametrize("error,code", [
    (httpx.ConnectError("connection refused"), "CLI_CONNECTION_FAILED"),
    (httpx.ReadTimeout("read timed out"), "CLI_RESPONSE_TIMEOUT"),
    (GmsResponseError("model_refusal"), "CLI_MODEL_REFUSAL"),
    (GmsResponseError("content_filter"), "CLI_PROVIDER_CONTENT_FILTER"),
    (GmsResponseError("output_limit"), "CLI_OUTPUT_LIMIT"),
    (RuntimeError("bug"), "CLI_UNEXPECTED_ERROR"),
])
def test_diagnostic_distinguishes_failure_causes(error, code):
    data=json.loads(describe_diagnostic(error, stage="gms", elapsed_ms=120))
    assert data["code"] == code
    assert data["elapsedMs"] == 120
    assert data["originalError"] == str(error)
    assert data["exceptionType"] == type(error).__name__

@pytest.mark.parametrize("stream", [False, True])
@pytest.mark.parametrize("diagnostics", [False, True])
def test_cli_shows_raw_http_error_only_when_enabled(monkeypatch,capsys,stream,diagnostics):
    import app.persona.gms_cli as cli
    body={"error":{"message":"upstream detail", "api_key":"private-test-key"}}
    generator=GmsReplyGenerator(config(),transport=httpx.MockTransport(
        lambda request:httpx.Response(403,json=body)))
    monkeypatch.setattr(cli,"get_reply_generator",lambda:generator)
    commands=iter(["hello","/quit"])
    async def read(*args,**kwargs):return next(commands)
    monkeypatch.setattr(cli,"read_line",read)
    asyncio.run(cli.run("komi",opening=False,stream=stream,diagnostics=diagnostics))
    output=capsys.readouterr().out
    assert "private-test-key" not in output
    if diagnostics:
        assert "CLI_PERMISSION_DENIED" in output and "upstream detail" in output
        assert "traceback" in output and "elapsedMs" in output
    else:
        assert "CLI_PERMISSION_DENIED" not in output and "upstream detail" not in output

@pytest.mark.parametrize("stream", [False, True])
def test_structured_refusal_retains_original_refusal_text(stream):
    body={"status":"completed","output":[{"type":"message","role":"assistant",
        "content":[{"type":"refusal","refusal":"actual refusal explanation"}]}]}
    content=("data: "+json.dumps({"type":"response.completed","response":body})+"\n\n") if stream else json.dumps(body)
    generator=GmsReplyGenerator(config(),transport=httpx.MockTransport(
        lambda request:httpx.Response(200,content=content)))
    generator.capture_diagnostics=True
    with pytest.raises(GmsResponseError) as captured:
        asyncio.run(generator.stream_result([],lambda _:None) if stream else generator.generate_result([]))
    data=json.loads(describe_diagnostic(captured.value,stage="gms",elapsed_ms=5))
    assert data["code"]=="CLI_MODEL_REFUSAL"
    assert "actual refusal explanation" in data["rawResponse"]
    assert data["stage"].startswith("parse")
    assert "CLI_ATTACK" not in json.dumps(data)

def test_stream_failure_keeps_error_event():
    event={"type":"response.failed","response":{"error":{"message":"provider failure detail"}}}
    generator=GmsReplyGenerator(config(),transport=httpx.MockTransport(
        lambda request:httpx.Response(200,content="data: "+json.dumps(event)+"\n\n")))
    generator.capture_diagnostics=True
    with pytest.raises(GmsResponseError) as captured:
        asyncio.run(generator.stream_result([],lambda _:None))
    assert "provider failure detail" in captured.value.diagnostic_raw

def test_raw_body_is_not_attached_to_api_exception_by_default():
    generator=GmsReplyGenerator(config(),transport=httpx.MockTransport(
        lambda request:httpx.Response(200,json={"status":"incomplete"})))
    with pytest.raises(GmsResponseError) as captured:
        asyncio.run(generator.generate_result([]))
    assert not hasattr(captured.value,"diagnostic_raw")

def test_redaction_leaves_valid_json_and_masks_credentials_not_error_details():
    error=RuntimeError('Bearer bearer-secret failed; api_key="quoted-secret"; url?token=query-secret')
    error.diagnostic_raw='{"error":"useful detail","password":"password-secret"}'
    data=json.loads(describe_diagnostic(error,stage="gms",elapsed_ms=0))
    output=json.dumps(data)
    for secret in ("bearer-secret","quoted-secret","query-secret","password-secret"):
        assert secret not in output
    assert "useful detail" in data["rawResponse"]


@pytest.mark.parametrize("has_text,expected",[(False,True),(True,False)])
def test_delay_notice_is_progress_only_and_stops_after_first_text(capsys,has_text,expected):
    from app.persona.gms_cli import delayed_notice
    from time import perf_counter
    asyncio.run(delayed_notice(lambda:has_text,started=perf_counter(),threshold=0))
    output=capsys.readouterr().out
    assert ("CLI_RESPONSE_DELAYED" in output) is expected
