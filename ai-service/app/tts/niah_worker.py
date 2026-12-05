"""Private RunPod endpoint for direct Niah synthesis."""

import asyncio
from functools import lru_cache
import hmac
import io
import os
from typing import Annotated

from fastapi import FastAPI, Header, HTTPException, Response
import numpy as np
from pydantic import BaseModel, StringConstraints
import soundfile as sf
from starlette.concurrency import run_in_threadpool

app = FastAPI()
synthesis_lock = asyncio.Lock()


class SpeechRequest(BaseModel):
    text: Annotated[str, StringConstraints(strip_whitespace=True, min_length=1, max_length=1000)]


@lru_cache(maxsize=1)
def _model():
    from voxcpm import VoxCPM

    return VoxCPM.from_pretrained("openbmb/VoxCPM2", load_denoiser=False, optimize=False)


def _synthesize(text: str) -> bytes:
    model = _model()
    samples = model.generate(
        text=text, reference_wav_path=os.environ["TTS_NIAH_REFERENCE_WAV"],
        inference_timesteps=16,
    )
    if not len(samples) or not np.isfinite(samples).all():
        raise ValueError("invalid audio")
    output = io.BytesIO()
    sf.write(output, samples, model.tts_model.sample_rate, format="WAV", subtype="PCM_16")
    return output.getvalue()


@app.post("/synthesize")
async def synthesize(request: SpeechRequest, authorization: str = Header("")):
    token = os.environ.get("TTS_RUNPOD_TOKEN")
    if not token or not os.environ.get("TTS_NIAH_REFERENCE_WAV"):
        raise HTTPException(503)
    if not hmac.compare_digest(authorization.encode(), f"Bearer {token}".encode()):
        raise HTTPException(401)
    try:
        async with synthesis_lock:
            audio = await run_in_threadpool(_synthesize, request.text)
    except Exception:
        raise HTTPException(502, "voice_synthesis_failed") from None
    return Response(audio, media_type="audio/wav")
