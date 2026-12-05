"""Run the two-provider TTS pipeline from the AI service directory."""

import argparse
import asyncio
from pathlib import Path

import httpx

from app.core.config import get_settings
from app.tts.config import get_tts_settings
from app.tts.pipeline import TtsError, synthesize


async def _run(args):
    # 서버(/tts)와 같은 설정을 읽는다: .env 또는 프로세스 환경변수(환경변수가 우선)
    settings = get_tts_settings()
    gms_key = get_settings().gms_api_key
    async with httpx.AsyncClient() as client:
        wav = await synthesize(
            args.text, args.voice_id,
            gms_url=settings.tts_gms_url,
            gms_key=gms_key.get_secret_value() if gms_key else "",
            gms_model=settings.tts_gms_model,
            gms_voice=settings.tts_gms_voice,
            runpod_url=settings.tts_runpod_url,
            runpod_token=settings.runpod_token,
            client=client,
            emotion=args.emotion,
            voice_style=settings.tts_gms_voice_styles.get(args.voice_id, ""),
        )
    with args.output.open("xb") as output:
        output.write(wav)


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--text", required=True)
    parser.add_argument("--voice-id", required=True)
    parser.add_argument("--emotion")
    parser.add_argument("--output", required=True, type=Path)
    args = parser.parse_args()
    try:
        asyncio.run(_run(args))
    except (TtsError, OSError) as error:
        parser.exit(1, f"{error}\n")


if __name__ == "__main__":
    main()
