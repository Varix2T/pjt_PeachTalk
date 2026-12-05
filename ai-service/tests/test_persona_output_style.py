import asyncio
import json
import httpx
import pytest
from app.persona.output_style import clean_persona_text
from app.persona.gms import GmsReplyGenerator
from pydantic import SecretStr
from app.persona.runtime import PersonaRuntime

pytestmark = pytest.mark.usefixtures("allow_cli_guardrail")

def config():
    return PersonaRuntime(_env_file=None,gms_api_key=SecretStr("test"),
        gms_chat_url="https://example.invalid/responses",gms_model="test",gms_protocol="responses")

def completed(text):
    return {"status":"completed","model":"test","output":[
        {"type":"message","role":"assistant","status":"completed",
         "content":[{"type":"output_text","text":text}]}]}

@pytest.mark.parametrize("raw,expected", [
    ("안녕 😊😍👍🏽", "안녕"),
    ("좋아 ♡ ♥ ☆ ★", "좋아 ♡ ♥ ☆ ★"),
    ("좋아 ♥️", "좋아 ♥"),
    ("하트 ❤️💕💖", "하트"),
    ("가족 👨‍👩‍👧‍👦 직업 👩🏽‍💻", "가족  직업"),
    ("국기 🇰🇷🏴\U000e0067\U000e0062\U000e007f", "국기"),
    ("키캡 1️⃣ #️⃣ 123 # *", "키캡   123 # *"),
    ("한글·漢字·abc·123·♡·☆·→·■·♣·♪", "한글·漢字·abc·123·♡·☆·→·■·♣·♪"),
    ("합성 ♥️‍🔥", "합성"),
    ("😀", ""),
])
def test_emoji_removed_but_text_symbols_preserved(raw,expected):
    assert clean_persona_text(raw)==expected

@pytest.mark.parametrize("stream", [False,True])
def test_cli_never_displays_or_reuses_emoji(monkeypatch,capsys,stream):
    import app.persona.gms_cli as cli
    payloads=[]
    def handle(request):
        payloads.append(json.loads(request.content))
        reply=completed("안녕 😊 ♥️ ☆")
        if not stream: return httpx.Response(200,json=reply)
        events=[{"type":"response.output_text.delta","delta":part} for part in ["안녕 ","😊"," ♥","️"," ☆"]]
        events.append({"type":"response.completed","response":reply})
        return httpx.Response(200,content="".join("data: "+json.dumps(e)+"\n\n" for e in events))
    generator=GmsReplyGenerator(config(),transport=httpx.MockTransport(handle))
    monkeypatch.setattr(cli,"get_reply_generator",lambda:generator)
    commands=iter(["hello","again","/quit"])
    async def read(*args,**kwargs): return next(commands)
    monkeypatch.setattr(cli,"read_line",read)
    asyncio.run(cli.run("komi",stream=stream,opening=False,idle_seconds=0))
    output=capsys.readouterr().out
    assert "😊" not in output and "️" not in output
    assert "안녕  ♥ ☆" in output
    assert payloads[1]["input"][2]=={"role":"assistant","content":"안녕  ♥ ☆"}
