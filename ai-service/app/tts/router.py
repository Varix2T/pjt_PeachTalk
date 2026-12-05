"""Internal TTS endpoint called by the Spring API."""

from typing import Annotated, Literal

import boto3
import httpx
from botocore.exceptions import BotoCoreError, ClientError
from fastapi import APIRouter
from pydantic import BaseModel, PositiveInt, StringConstraints
from starlette.concurrency import run_in_threadpool

from app.core.config import get_settings
from app.core.errors import AppError
from app.tts.config import TtsSettings, get_tts_settings
from app.tts.pipeline import TtsError, synthesize, synthesize_niah

router = APIRouter()
WAV_CONTENT_TYPE = "audio/wav"


class TtsRequest(BaseModel):
    userId: PositiveInt
    characterId: PositiveInt
    messageId: PositiveInt
    text: Annotated[str, StringConstraints(strip_whitespace=True, min_length=1, max_length=1000)]
    emotion: str | None = None
    voiceId: Annotated[str, StringConstraints(min_length=1, max_length=50, pattern=r"^[a-zA-Z0-9_-]+$")]


class TtsResponse(BaseModel):
    storageKey: str
    contentType: Literal["audio/wav"] = WAV_CONTENT_TYPE


def _store_wav(bucket: str, key: str, wav: bytes, settings: TtsSettings) -> None:
    # boto3 클라이언트는 with 문을 지원하지 않는다 (1.43 기준). 다 쓰면 close로 연결을 돌려준다
    s3 = boto3.client("s3", **settings.s3_client_kwargs())
    try:
        s3.put_object(Bucket=bucket, Key=key, Body=wav, ContentType=WAV_CONTENT_TYPE)
    finally:
        s3.close()


@router.post("/tts", response_model=TtsResponse)
async def create_voice(request: TtsRequest) -> TtsResponse:
    # TTS·S3 설정은 .env(또는 환경변수)를 읽는 TtsSettings에서 가져온다. os.getenv는 .env 파일을 보지 못한다
    settings = get_tts_settings()
    bucket = settings.storage_s3_bucket.strip()
    if not bucket:
        raise AppError("TTS_UNAVAILABLE", "음성 저장소가 설정되지 않았습니다.", 503)

    gms_key = get_settings().gms_api_key
    try:
        async with httpx.AsyncClient() as client:
            if request.voiceId == "niah_voice" and settings.tts_niah_synthesis_url.strip():
                wav = await synthesize_niah(
                    request.text, settings.tts_niah_synthesis_url.strip(), settings.runpod_token, client,
                )
            else:
                wav = await synthesize(
                    request.text,
                    request.voiceId,
                    gms_url=settings.tts_gms_url,
                    gms_key=gms_key.get_secret_value() if gms_key else "",
                    gms_model=settings.tts_gms_model,
                    gms_voice=settings.tts_gms_voice,
                    runpod_url=settings.tts_runpod_url,
                    runpod_token=settings.runpod_token,
                    client=client,
                    emotion=request.emotion,
                    voice_style=settings.tts_gms_voice_styles.get(request.voiceId, ""),
                )
    except TtsError as error:
        if error.code == "invalid_request":
            raise AppError("VALIDATION_ERROR", "읽을 수 있는 대사가 필요합니다.", 422) from None
        if error.code == "voice_not_configured":
            raise AppError("VOICE_NOT_CONFIGURED", "등록되지 않은 음성입니다.", 422) from None
        if error.code == "timeout":
            raise AppError("TTS_TIMEOUT", "음성 합성 시간이 초과되었습니다.", 504) from None
        if error.code in {"not_configured", "unavailable"}:
            raise AppError("TTS_UNAVAILABLE", "음성 합성을 사용할 수 없습니다.", 503) from None
        raise AppError("TTS_UPSTREAM_ERROR", "음성 합성에 실패했습니다.", 502) from None

    key = f"chat-audio/{request.characterId}/{request.messageId}.wav"
    try:
        await run_in_threadpool(_store_wav, bucket, key, wav, settings)
    except (BotoCoreError, ClientError):
        raise AppError("TTS_UNAVAILABLE", "음성 파일을 저장하지 못했습니다.", 503) from None
    return TtsResponse(storageKey=key)
