import asyncio
import json
import httpx
import pytest
from app.persona.cli_errors import describe_error,GmsResponseError,incomplete_error
from app.persona.cli_input import console_line
from app.persona.gms_cli import cli_messages,remember_initiative
from app.persona.gms import GmsReplyGenerator
from pydantic import SecretStr
from app.persona.runtime import PersonaRuntime

pytestmark = pytest.mark.usefixtures("allow_cli_guardrail")

def config():
    return PersonaRuntime(_env_file=None, gms_api_key=SecretStr("test"),
        gms_chat_url="https://example.invalid/responses", gms_model="test",
        gms_protocol="responses")

def completed(text="hello"):
    return {"status":"completed","model":"test","output":[
        {"type":"message","role":"assistant","status":"completed",
         "content":[{"type":"output_text","text":text}]}]}

@pytest.mark.parametrize("status",[400,401,403,404,429,500])
def test_http_error_does_not_print_sensitive_provider_details(status):
    request=httpx.Request("POST","https://example.invalid/SECRET_URL",headers={"Authorization":"Bearer SECRET_KEY"})
    response=httpx.Response(status,request=request,text="SECRET_BODY")
    error=httpx.HTTPStatusError("SECRET_ERROR",request=request,response=response)
    message=describe_error(error,stage="gms")
    assert json.loads(message)["code"] == f"HTTP_{status}"
    assert set(json.loads(message)) == {"code", "message"}
    assert "SECRET" not in message

@pytest.mark.parametrize("error,code",[
    (TimeoutError("SECRET"),"HTTP_504"),
    (httpx.ConnectError("SECRET"),"HTTP_502"),
    (GmsResponseError("model_refusal"),"HTTP_502"),
    (GmsResponseError("stream_interrupted"),"HTTP_502"),
    (RuntimeError("SECRET"),"HTTP_500"),
])
def test_other_errors_are_specific_and_safe(error,code):
    message=describe_error(error,stage="gms")
    assert json.loads(message)["code"] == code and "SECRET" not in message
    assert set(json.loads(message)) == {"code", "message"}

def test_output_limit_is_not_reported_as_guardrail_block():
    error=incomplete_error({"incomplete_details":{"reason":"max_output_tokens"}})
    assert error.reason=="output_limit"
    assert json.loads(describe_error(error,stage="gms"))["code"] == "HTTP_502"

def test_model_refusal_is_identified():
    response=completed()
    response["output"][0]["content"]=[{"type":"refusal","refusal":"SECRET_REFUSAL"}]
    generator=GmsReplyGenerator(config(),transport=httpx.MockTransport(
        lambda request:httpx.Response(200,json=response)))
    with pytest.raises(GmsResponseError) as captured:
        asyncio.run(generator.generate_result([]))
    assert captured.value.reason=="model_refusal"
    assert "SECRET" not in describe_error(captured.value,stage="gms")

class Clock:
    value=0.0
    def now(self):return self.value
    async def sleep(self,seconds):self.value+=seconds

def test_idle_fires_once_until_user_returns():
    timer=Clock()
    calls=[]
    output=[]
    def key():
        return "\r" if timer.value>=3 else None
    async def idle():calls.append(timer.value)
    text=asyncio.run(console_line(key,output.append,idle,idle_seconds=1,clock=timer.now,sleep=timer.sleep))
    assert text==""
    assert len(calls)==1
    assert output[0].endswith(": ")

def test_typing_a_draft_prevents_idle_messages():
    timer=Clock()
    sent=False
    calls=[]
    def key():
        nonlocal sent
        if not sent:
            sent=True
            return "a"
        return "\r" if timer.value>=3 else None
    async def idle():calls.append(timer.value)
    text=asyncio.run(console_line(key,lambda text:None,idle,idle_seconds=1,clock=timer.now,sleep=timer.sleep))
    assert text=="a" and calls==[]

def test_idle_zero_disables_initiative():
    timer=Clock()
    calls=[]
    async def idle():calls.append(True)
    asyncio.run(console_line(lambda:"\r" if timer.value>=2 else None,
        lambda text:None,idle,idle_seconds=0,clock=timer.now,sleep=timer.sleep))
    assert calls==[]

def test_initiative_is_not_a_fake_user_message():
    opening=cli_messages("komi",[],event="opening")
    assert [m["role"] for m in opening]==["system","developer"]
    history=[]
    remember_initiative(history,"opening")
    next_messages=cli_messages("komi",history,text="hello")
    assert [m["role"] for m in next_messages]==["system","assistant","user"]
    assert next_messages[1]["content"]=="opening"

def test_multiple_initiatives_merge_into_last_assistant_and_keep_twenty_pairs():
    history=[{"role":"user" if i%2==0 else "assistant","content":str(i)} for i in range(40)]
    remember_initiative(history,"new topic")
    assert len(history)==40
    assert history[0]["content"]=="0"
    assert history[-1]["content"]=="39\nnew topic"
    messages=cli_messages("komi",history,text="current")
    assert len(messages)==42

def test_cli_opening_idle_and_normal_turn_have_expected_history(monkeypatch,capsys):
    import app.persona.gms_cli as cli
    payloads=[]
    def handle(request):
        payloads.append(json.loads(request.content))
        return httpx.Response(200,json=completed("reply"))
    generator=GmsReplyGenerator(config(),transport=httpx.MockTransport(handle))
    monkeypatch.setattr(cli,"get_reply_generator",lambda:generator)
    read_count=0
    async def read(on_idle,**kwargs):
        nonlocal read_count
        read_count+=1
        if read_count==1:return "hello"
        await on_idle()
        return "/quit"
    monkeypatch.setattr(cli,"read_line",read)
    asyncio.run(cli.run("komi",stream=False))
    assert len(payloads)==3
    assert [m["role"] for m in payloads[0]["input"]]==["system","developer"]
    assert [m["role"] for m in payloads[1]["input"]]==["system","assistant","user"]
    assert [m["role"] for m in payloads[2]["input"]]==["system","assistant","user","assistant","developer"]
    text=capsys.readouterr().out
    assert "event=opening" in text and "event=idle" in text

def test_pause_prevents_idle_request_and_resume_restores_it(monkeypatch):
    import app.persona.gms_cli as cli
    payloads=[]
    def handle(request):
        payloads.append(json.loads(request.content))
        return httpx.Response(200,json=completed())
    generator=GmsReplyGenerator(config(),transport=httpx.MockTransport(handle))
    monkeypatch.setattr(cli,"get_reply_generator",lambda:generator)
    commands=iter(["/pause","/resume","/quit"])
    async def read(on_idle,**kwargs):
        await on_idle()
        return next(commands)
    monkeypatch.setattr(cli,"read_line",read)
    asyncio.run(cli.run("komi",stream=False,opening=False))
    # First read triggers idle; pause suppresses it; resume permits the next idle.
    assert len(payloads)==2


def test_current_always_contains_persona_rules():
    from app.persona.conversation_rules import SERVICE_RULES
    assert SERVICE_RULES in cli_messages("komi", [], text="hello")[0]["content"]

@pytest.mark.parametrize("mode", ["profile-only", "unknown"])
def test_persona_off_is_rejected_before_model_call(mode):
    import app.persona.gms_cli as cli
    with pytest.raises(ValueError, match="항상 ON"):
        cli_messages("komi", [], text="hello", prompt_mode=mode)
    with pytest.raises(ValueError, match="항상 ON"):
        asyncio.run(cli.run("komi", prompt_mode=mode))

def test_cli_does_not_add_partial_reply_to_next_history(monkeypatch,capsys):
    def sse(events):
        return "".join("data: " + json.dumps(event) + "\n\n" for event in events)
    import app.persona.gms_cli as cli
    seen=[]
    def handle(request):
        payload=json.loads(request.content)
        seen.append(payload)
        events=([{"type":"response.output_text.delta","delta":"partial"}] if len(seen)==1 else [
            {"type":"response.output_text.delta","delta":"hello"},
            {"type":"response.completed","response":completed()}])
        return httpx.Response(200,content=sse(events))
    generator=GmsReplyGenerator(config(),transport=httpx.MockTransport(handle))
    monkeypatch.setattr(cli,"get_reply_generator",lambda:generator)
    inputs=iter(["first","second","/quit"])
    monkeypatch.setattr("builtins.input",lambda _:next(inputs))
    asyncio.run(cli.run("komi", opening=False))
    assert len(seen)==2
    assert [m["role"] for m in seen[1]["input"]]==["system","user"]
    assert seen[1]["input"][-1]["content"]=="second"
    assert "first_text_ms=" in capsys.readouterr().out


def test_input_arriving_during_idle_waits_until_idle_finishes():
    timer = Clock()
    events = []
    keys = iter(["h", "i", "\r"])
    def read_key():
        events.append(("read", timer.value))
        return next(keys) if timer.value >= 2 else None
    async def idle():
        events.append(("idle_start", timer.value))
        await timer.sleep(3)
        events.append(("idle_end", timer.value))
    text = asyncio.run(console_line(read_key, lambda _: None, idle,
        idle_seconds=1, clock=timer.now, sleep=timer.sleep))
    assert text == "hi"
    start = next(t for name, t in events if name == "idle_start")
    end = next(t for name, t in events if name == "idle_end")
    assert not any(start < t < end for name, t in events if name == "read")
    assert len([name for name, _ in events if name == "idle_start"]) == 1


def test_removed_topic_command_does_not_call_model(monkeypatch, capsys):
    import app.persona.gms_cli as cli
    payloads = []
    generator = GmsReplyGenerator(config(), transport=httpx.MockTransport(
        lambda request: (payloads.append(json.loads(request.content)) or httpx.Response(200, json=completed()))))
    monkeypatch.setattr(cli, "get_reply_generator", lambda: generator)
    commands = iter(["/topic", "/quit"])
    async def read(*args, **kwargs): return next(commands)
    monkeypatch.setattr(cli, "read_line", read)
    asyncio.run(cli.run("komi", opening=False, idle_seconds=0))
    assert payloads == []
    assert "/topic:" not in capsys.readouterr().out
    with pytest.raises(ValueError):
        cli_messages("komi", [], event="topic")
