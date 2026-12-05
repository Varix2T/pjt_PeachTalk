import asyncio
import base64
import io
import json
import wave
from unittest.mock import AsyncMock, Mock

import boto3
import httpx

import pytest
from botocore.exceptions import NoCredentialsError
from fastapi.testclient import TestClient

from app.tts import router
from app.tts.config import TtsSettings, get_tts_settings
from app.tts.pipeline import TtsError, synthesize
from main import app


@pytest.fixture
def tts_settings(monkeypatch):
    """TTS 설정을 테스트 값으로 바꾼다. .env나 PC 환경변수의 실제 값이 섞이지 않게 _env_file=None으로 만든다."""
    settings = TtsSettings(
        _env_file=None,
        storage_s3_bucket="test-audio",
        tts_gms_url="https://gms.test/interactions", tts_gms_model="tts-model", tts_gms_voice="Kore",
        tts_runpod_url="https://runpod.test/convert", tts_runpod_token="worker-token",
        tts_gms_voice_styles={"komi_voice": "Light and playful."},
    )
    monkeypatch.setattr(router, "get_tts_settings", lambda: settings)
    return settings


@pytest.fixture
def voice_request(tts_settings, monkeypatch):
    synthesize = AsyncMock(return_value=b"test-wav")
    store = Mock()
    monkeypatch.setattr(router, "synthesize", synthesize)
    monkeypatch.setattr(router, "_store_wav", store)
    body = {
        "userId": 1, "characterId": 2, "messageId": 3,
        "text": "반가워.", "emotion": "happy", "voiceId": "ayaa_voice",
    }
    return body, synthesize, store


@pytest.mark.parametrize("voice_id", ["ayaa_voice", "komi_voice", "niah_voice"])
def test_voice_id_reaches_pipeline_and_api_returns_storage_key(voice_request, tts_settings, voice_id):
    body, synthesize, store = voice_request
    response = TestClient(app).post("/tts", json={**body, "voiceId": voice_id})

    assert response.status_code == 200
    assert response.json() == {"storageKey": "chat-audio/2/3.wav", "contentType": "audio/wav"}
    assert synthesize.await_args.args == (body["text"], voice_id)
    assert synthesize.await_args.kwargs["emotion"] == body["emotion"]
    assert synthesize.await_args.kwargs["voice_style"] == tts_settings.tts_gms_voice_styles.get(voice_id, "")
    store.assert_called_once_with("test-audio", "chat-audio/2/3.wav", b"test-wav", tts_settings)


@pytest.mark.parametrize("voice_id, voice_style", [
    ("komi_voice", "Light and playful."),
    ("niah_voice", ""),
])
def test_gemini_receives_profile_and_emotion_in_style_only(voice_id, voice_style):
    buffer = io.BytesIO()
    with wave.open(buffer, "wb") as audio:
        audio.setparams((1, 2, 24000, 0, "NONE", "not compressed"))
        audio.writeframes(b"\x00\x00")
    wav = buffer.getvalue()
    styles = []

    def respond(request):
        if request.url.host == "gms.test":
            part = json.loads(request.content)["input"][0]["content"][0]
            assert part["text"] == ("오늘 뭐 했어?" if voice_style else "오늘 뭐 했어? ♡☆")
            styles.append(part["annotations"][0]["style"])
            return httpx.Response(200, json={"output_audio": {"data": base64.b64encode(wav).decode()}})
        assert request.headers["X-Voice-Id"] == voice_id
        assert request.content == wav
        return httpx.Response(200, content=wav)

    async def run():
        async with httpx.AsyncClient(transport=httpx.MockTransport(respond)) as client:
            for emotion in ("happy", "neutral", "unknown", None):
                assert await synthesize(
                    "오늘 뭐 했어? ♡☆", voice_id,
                    gms_url="https://gms.test", gms_key="test", gms_model="tts", gms_voice="Kore",
                    runpod_url="https://runpod.test/convert", runpod_token="test", client=client,
                    emotion=emotion, voice_style=voice_style,
                ) == wav

    asyncio.run(run())
    if voice_style:
        assert all(voice_style in style for style in styles)
        assert "lift in warmth and energy" in styles[0]
    else:
        assert styles[0] == (
            "Natural conversational Korean, with short natural endings. "
            "Sound warmly pleased, with a light and slightly lively delivery."
        )
        assert styles[1] == "Natural conversational Korean, with short natural endings. Speak evenly at a relaxed pace."
    assert styles[1] == styles[2] == styles[3]


def test_pipeline_receives_tts_settings_not_process_env(voice_request, monkeypatch):
    # 설정은 TtsSettings에서만 온다. 프로세스 환경변수에 다른 값이 있어도 그쪽을 읽지 않는다
    monkeypatch.setenv("TTS_RUNPOD_URL", "https://wrong.test/convert")
    body, synthesize, _ = voice_request

    TestClient(app).post("/tts", json=body)

    kwargs = synthesize.await_args.kwargs
    assert kwargs["gms_url"] == "https://gms.test/interactions"
    assert kwargs["gms_model"] == "tts-model"
    assert kwargs["gms_voice"] == "Kore"
    assert kwargs["runpod_url"] == "https://runpod.test/convert"
    assert kwargs["runpod_token"] == "worker-token"


def test_missing_bucket_is_unavailable_before_synthesis(voice_request, monkeypatch):
    monkeypatch.setattr(router, "get_tts_settings", lambda: TtsSettings(_env_file=None, storage_s3_bucket="  "))
    body, synthesize, store = voice_request

    response = TestClient(app).post("/tts", json=body)

    assert response.status_code == 503
    assert response.json()["code"] == "TTS_UNAVAILABLE"
    synthesize.assert_not_awaited()
    store.assert_not_called()


@pytest.mark.parametrize(("error_code", "status", "api_code"), [
    ("voice_not_configured", 422, "VOICE_NOT_CONFIGURED"),
    ("timeout", 504, "TTS_TIMEOUT"),
    ("upstream_failure", 502, "TTS_UPSTREAM_ERROR"),
    ("unavailable", 503, "TTS_UNAVAILABLE"),
])
def test_synthesis_error_uses_shared_api_contract(voice_request, error_code, status, api_code):
    body, synthesize, store = voice_request
    synthesize.side_effect = TtsError("runpod", error_code)

    response = TestClient(app).post("/tts", json=body)

    assert response.status_code == status
    assert response.json()["code"] == api_code
    store.assert_not_called()


def test_s3_failure_does_not_return_a_storage_key(voice_request):
    body, _, store = voice_request
    store.side_effect = NoCredentialsError()

    response = TestClient(app).post("/tts", json=body)

    assert response.status_code == 503
    assert response.json()["code"] == "TTS_UNAVAILABLE"


# --- 설정 읽기 ---------------------------------------------------------------

def test_settings_are_read_from_env_file(tmp_path, monkeypatch):
    # 서버는 .env를 파일로 마운트한다(환경변수 아님). 다른 모듈처럼 .env에서 읽혀야 한다
    for name in ("TTS_GMS_URL", "TTS_RUNPOD_TOKEN", "STORAGE_S3_BUCKET", "AWS_ACCESS_KEY_ID", "AWS_SECRET_ACCESS_KEY"):
        monkeypatch.delenv(name, raising=False)
    env = tmp_path / ".env"
    env.write_text(
        "TTS_GMS_URL=https://gms.test/interactions\n"
        "TTS_GMS_MODEL=tts-model\n"
        "TTS_GMS_VOICE=Kore\n"
        "TTS_RUNPOD_URL=https://runpod.test/convert\n"
        "TTS_RUNPOD_TOKEN=worker-token\n"
        "STORAGE_S3_BUCKET=peachtalk-tts-test\n"
        "STORAGE_S3_REGION=ap-northeast-2\n"
        "AWS_ACCESS_KEY_ID=AKIATEST\n"
        "AWS_SECRET_ACCESS_KEY=secret-value\n",
        encoding="utf-8",
    )

    settings = TtsSettings(_env_file=env)

    assert settings.tts_gms_url == "https://gms.test/interactions"
    assert settings.tts_gms_model == "tts-model"
    assert settings.tts_gms_voice == "Kore"
    assert settings.tts_runpod_url == "https://runpod.test/convert"
    assert settings.runpod_token == "worker-token"
    assert settings.storage_s3_bucket == "peachtalk-tts-test"
    assert settings.s3_client_kwargs() == {
        "region_name": "ap-northeast-2", "aws_access_key_id": "AKIATEST", "aws_secret_access_key": "secret-value",
    }
    # 비밀값은 repr·로그에 그대로 찍히지 않는다
    assert "worker-token" not in repr(settings) and "secret-value" not in repr(settings)


def test_process_env_overrides_env_file(tmp_path, monkeypatch):
    env = tmp_path / ".env"
    env.write_text("STORAGE_S3_BUCKET=from-file\n", encoding="utf-8")
    monkeypatch.setenv("STORAGE_S3_BUCKET", "from-env")

    assert TtsSettings(_env_file=env).storage_s3_bucket == "from-env"


def test_s3_uses_default_credential_chain_without_keys(monkeypatch):
    # 키를 하나만 주거나 안 주면 boto3 기본 자격증명(환경변수·~/.aws·IAM 역할) 순서를 따른다
    for name in ("AWS_ACCESS_KEY_ID", "AWS_SECRET_ACCESS_KEY", "STORAGE_S3_REGION"):
        monkeypatch.delenv(name, raising=False)
    assert TtsSettings(_env_file=None).s3_client_kwargs() == {"region_name": "ap-northeast-2"}
    half = TtsSettings(_env_file=None, aws_access_key_id="AKIATEST", storage_s3_region="us-east-1")
    assert half.s3_client_kwargs() == {"region_name": "us-east-1"}


def test_store_wav_passes_settings_to_boto3(monkeypatch):
    client = Mock()
    boto_client = Mock(return_value=client)
    monkeypatch.setattr(router.boto3, "client", boto_client)
    settings = TtsSettings(_env_file=None, storage_s3_region="ap-northeast-2",
                           aws_access_key_id="AKIATEST", aws_secret_access_key="secret-value")

    router._store_wav("test-audio", "chat-audio/2/3.wav", b"test-wav", settings)

    boto_client.assert_called_once_with(
        "s3", region_name="ap-northeast-2", aws_access_key_id="AKIATEST", aws_secret_access_key="secret-value")
    client.put_object.assert_called_once_with(
        Bucket="test-audio", Key="chat-audio/2/3.wav", Body=b"test-wav", ContentType="audio/wav")
    client.close.assert_called_once_with()


def test_store_wav_uses_a_real_boto3_client(monkeypatch):
    # Mock이 아닌 실제 boto3 클라이언트로 호출한다. boto3 1.43의 클라이언트는 with 문을 지원하지 않는다 (로컬 테스트에서 TypeError로 발견)
    from botocore.stub import Stubber

    created = {}
    real_client = boto3.client
    def make_client(service, **kwargs):
        created["client"] = real_client(service, **kwargs)
        created["stubber"] = Stubber(created["client"])
        created["stubber"].add_response("put_object", {}, {
            "Bucket": "test-audio", "Key": "chat-audio/2/3.wav", "Body": b"test-wav", "ContentType": "audio/wav"})
        created["stubber"].activate()
        return created["client"]
    monkeypatch.setattr(router.boto3, "client", make_client)
    settings = TtsSettings(_env_file=None, aws_access_key_id="AKIATEST", aws_secret_access_key="secret-value")

    router._store_wav("test-audio", "chat-audio/2/3.wav", b"test-wav", settings)

    created["stubber"].assert_no_pending_responses()


def test_get_tts_settings_is_cached():
    get_tts_settings.cache_clear()
    try:
        assert get_tts_settings() is get_tts_settings()
    finally:
        get_tts_settings.cache_clear()

@pytest.mark.parametrize("voice_id", ["niah_voice", "ayaa_voice", "komi_voice"])
def test_optional_niah_endpoint_only_routes_niah(voice_request, tts_settings, monkeypatch, voice_id):
    body, gemini, store = voice_request
    tts_settings.tts_niah_synthesis_url = "https://runpod.test/synthesize"
    direct = AsyncMock(return_value=b"niah-wav")
    monkeypatch.setattr(router, "synthesize_niah", direct)

    response = TestClient(app).post("/tts", json={**body, "voiceId": voice_id})

    assert response.status_code == 200
    if voice_id == "niah_voice":
        gemini.assert_not_awaited()
        direct.assert_awaited_once()
        assert direct.await_args.args[:3] == (body["text"], tts_settings.tts_niah_synthesis_url, "worker-token")
        store.assert_called_once_with("test-audio", "chat-audio/2/3.wav", b"niah-wav", tts_settings)
    else:
        direct.assert_not_awaited()
        gemini.assert_awaited_once()
