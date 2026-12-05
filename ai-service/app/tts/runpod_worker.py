"""Private RunPod HTTP worker. Start from the Seed-VC checkout directory."""

import asyncio
from argparse import Namespace
from functools import lru_cache
import hmac
import json
import os
from pathlib import Path
from tempfile import TemporaryDirectory

from fastapi import FastAPI, Header, HTTPException, Request, Response
from fastapi.concurrency import run_in_threadpool
import numpy as np
import pyworld
import soundfile as sf
from scipy.ndimage import gaussian_filter1d
from scipy.signal import butter, sosfiltfilt

app = FastAPI()
conversion_lock = asyncio.Lock()
MAX_WAV_BYTES = 2_000_000


@lru_cache(maxsize=1)
def _openvoice_model():
    from openvoice.api import OpenVoiceBaseClass, ToneColorConverter

    class WorkerToneColorConverter(ToneColorConverter):
        def __init__(self, config_path):
            OpenVoiceBaseClass.__init__(self, config_path, device="cpu")
            self.watermark_model = None

    model_dir = Path(os.environ["TTS_OPENVOICE_MODEL_DIR"])
    converter = WorkerToneColorConverter(str(model_dir / "config.json"))
    converter.load_ckpt(str(model_dir / "checkpoint.pth"))
    return converter


def _convert_openvoice(source: Path, reference: str):
    converter = _openvoice_model()
    source_path = str(source)
    converted = converter.convert(
        source_path, converter.extract_se(source_path), converter.extract_se(reference),
    )
    return converter.hps.data.sampling_rate, converted


def _soften_delivery(samples, rate):
    """Soften loud consonants and the ending while keeping the original timing."""
    if len(samples) <= 9:
        return samples
    brightness = sosfiltfilt(butter(2, 1550, "highpass", fs=rate, output="sos"), samples)
    bright = samples + 0.20 * brightness
    envelope = np.sqrt(gaussian_filter1d(bright * bright, rate * 0.009))
    active = np.flatnonzero(envelope > 0.035)
    if not active.size:
        return samples
    threshold = np.quantile(envelope[envelope > 0.015], 0.73)
    gain = np.minimum(1, (threshold / np.maximum(envelope, 1e-8)) ** 0.24)
    sharp = sosfiltfilt(butter(2, 3200, "highpass", fs=rate, output="sos"), bright)
    softened = (bright - 0.17 * sharp) * gain
    end = active[-1]
    start = max(0, end - round(0.22 * rate))
    progress = np.clip((np.arange(len(samples)) - start) / max(1, end - start), 0, 1)
    softened *= 1 - 0.065 * (1 - np.cos(np.pi * progress))
    return softened * min(np.linalg.norm(samples) / np.linalg.norm(softened),
                          0.97 / np.max(np.abs(softened)))


def _convert(data, profile):
    with TemporaryDirectory() as folder:
        source = Path(folder) / "source.wav"
        source.write_bytes(data)
        backend = profile.get("backend", "seed_vc")
        if backend == "openvoice":
            rate, converted = _convert_openvoice(source, profile["reference"])
        elif backend == "seed_vc":
            rate, converted = _convert_seed_vc(source, profile)
        else:
            raise ValueError("unsupported voice conversion backend")
        if not len(converted) or not np.isfinite(converted).all():
            raise ValueError("invalid audio")
        peak = np.max(np.abs(converted))
        if peak > 0.98:
            converted = converted * (0.98 / peak)
        output = Path(folder) / "converted.wav"
        sf.write(output, converted, rate, subtype="PCM_16")
        return output.read_bytes()


def _convert_seed_vc(source: Path, profile):
    from inference_v2 import convert_voice_v2

    args = Namespace(
        diffusion_steps=30, length_adjust=1.0, intelligibility_cfg_rate=0.7,
        similarity_cfg_rate=0.7, top_p=0.9, temperature=1.0,
        repetition_penalty=1.0, convert_style=False, anonymization_only=False,
        compile=False, ar_checkpoint_path=None, cfm_checkpoint_path=None,
    )
    rate, converted = convert_voice_v2(str(source), profile["reference"], args)
    pitch_hz = profile.get("pitch_hz")
    if pitch_hz:
        original, source_rate = sf.read(source)
        guide, guide_time = pyworld.harvest(original, source_rate, f0_floor=85, f0_ceil=550)
        converted = np.ascontiguousarray(converted, dtype=np.float64)
        f0, times = pyworld.harvest(converted, rate, f0_floor=125, f0_ceil=650)
        voiced = guide > 0
        if voiced.any() and (f0 > 0).any():
            contour = np.interp(times * (len(original) / source_rate) / (len(converted) / rate),
                                guide_time[voiced], np.log2(guide[voiced] / np.median(guide[voiced])))
            target = pitch_hz * np.exp2(np.clip(contour, -0.55, 0.6))
            spectrum = pyworld.cheaptrick(converted, f0, times, rate, f0_floor=125)
            noise = pyworld.d4c(converted, f0, times, rate)
            converted = pyworld.synthesize(np.where(f0 > 0, target, 0), spectrum, noise, rate)[:len(converted)]
    if not len(converted) or not np.isfinite(converted).all():
        raise ValueError("invalid audio")
    if profile.get("soft_delivery"):
        converted = _soften_delivery(converted, rate)
    return rate, converted


@app.post("/convert")
async def convert(request: Request, authorization: str = Header(""), x_voice_id: str = Header("")):
    token = os.environ.get("TTS_RUNPOD_TOKEN")
    if not token:
        raise HTTPException(503)
    if not hmac.compare_digest(authorization.encode(), f"Bearer {token}".encode()):
        raise HTTPException(401)
    profile = json.loads(os.environ.get("TTS_VOICE_PROFILES", "{}")).get(x_voice_id)
    if not profile:
        raise HTTPException(404)
    data = bytearray()
    async for chunk in request.stream():
        if len(data) + len(chunk) > MAX_WAV_BYTES:
            raise HTTPException(413)
        data.extend(chunk)
    try:
        async with conversion_lock:
            result = await run_in_threadpool(_convert, bytes(data), profile)
    except Exception:
        raise HTTPException(502, "voice_conversion_failed") from None
    return Response(result, media_type="audio/wav")
