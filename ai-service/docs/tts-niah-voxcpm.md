# Niah VoxCPM2 RunPod worker

Run the worker in a dedicated Python environment with CUDA PyTorch, VoxCPM2, FastAPI, Uvicorn, NumPy, and SoundFile. Stage the approved 0–5 second reference WAV on the Pod.

Set `TTS_NIAH_REFERENCE_WAV` to the WAV path and reuse the existing `TTS_RUNPOD_TOKEN`. Start the worker on a separate RunPod HTTP port, such as 8001, from the AI service directory.

```sh
python -m uvicorn app.tts.niah_worker:app --host 0.0.0.0 --port 8001
```

After verifying an authenticated POST to `/synthesize` returns a playable WAV, set `TTS_NIAH_SYNTHESIS_URL` in the AI service to the full proxied endpoint URL. An empty value routes Niah through the existing pipeline. Aya and Komi use the existing Gemini and OpenVoice settings. Set the existing `TTS_GMS_MODEL` to `gemini-3.8-flash-tts` to match the approved previews.
