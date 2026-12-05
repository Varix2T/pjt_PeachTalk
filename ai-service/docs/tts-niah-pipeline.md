# 니아 TTS 연결부 · S15P31C109-256

AI 서비스는 GMS에서 PCM WAV를 생성하고 RunPod 변환 워커에 전송한다. 워커는 음성 ID에 연결된 참조 파일과 변환 엔진을 사용한다. CLI는 WAV를 로컬에 저장하고, FastAPI는 WAV를 비공개 S3에 저장한다.

## Spring 연동

Spring이 DB의 `characters.voice_id`를 읽어 FastAPI의 `POST /tts` 요청에 `voiceId`로 전달한다. 아야는 `ayaa_voice`, 코미는 `komi_voice`, 니아는 `niah_voice`를 사용한다.

```json
{"userId":1,"characterId":2,"messageId":3,"text":"오늘 많이 힘들었겠다.","emotion":"worried","voiceId":"niah_voice"}
```

성공 응답은 `{"storageKey":"chat-audio/2/3.wav","contentType":"audio/wav"}`다. 같은 메시지를 재합성하면 같은 키에 저장된다. 오류는 Jira [314번](https://ssafy.atlassian.net/browse/S15P31C109-314)의 `{code,message}` 형식을 따른다.

FastAPI는 아래 실험 실행 절의 GMS·RunPod 설정과 `STORAGE_S3_BUCKET`, `STORAGE_S3_REGION`을 다른 모듈과 같이 `.env` 파일 또는 프로세스 환경변수에서 읽는다(`app/tts/config.py`의 `TtsSettings`, 환경변수가 우선). 서버 Compose는 `ai.env`를 `/app/.env`로 마운트하므로 그 파일에 적으면 된다. 리전 기본값은 `ap-northeast-2`다. S3 자격증명은 `AWS_ACCESS_KEY_ID`·`AWS_SECRET_ACCESS_KEY`를 `.env`에 두면 그 키를 쓰고, 비워 두면 AWS SDK 기본 자격증명 체계(EC2 IAM 역할 권장)를 따른다. `chat-audio/*`에 대한 `s3:PutObject` 권한이 필요하다. 앱은 Spring의 음성 API로 요청·조회·재생한다.

## 실험 실행

RunPod에서 Seed-VC v2 체크아웃을 작업 디렉터리로 사용한다. Seed-VC Python 환경에 FastAPI, uvicorn, pyworld가 필요하다. 환경변수 `TTS_RUNPOD_TOKEN`에는 공유 비밀값을, `TTS_VOICE_PROFILES`에는 음성 ID별 참조 경로와 선택적 기준 음높이를 JSON으로 설정한다. 니아 B의 예는 아래와 같다.

```json
{"niah_voice":{"reference":"/workspace/tts-data/niah-seed-ab/ref-B.wav","pitch_hz":280}}
```

니아 B의 앱 미리 듣기에 사용한 청취 기준 파일은 개인 작업 공간의 `output/niah-seed-b-question-trimmed.wav`이다. 앞부분 잡음을 잘라낸 파일이다. 위의 워커 설정은 기준 음높이를 지정하며, 이 샘플에 적용한 앞부분 컷을 새 대사에 자동으로 재현하지는 않는다.

니아의 새 억양 기준은 개인 작업 공간의 `output/niah-prosody-contrast-guide.wav`이다. 같은 대사에서 차분하게 묻고, 짧게 쉰 뒤 두 번째 문장을 조용히 건네는 Gemini 낭독을 선택했다. 이 가이드에 니아 B 참조 음색을 적용하고 첫소리 품질을 확인한 뒤 앱의 청취 기준 파일을 교체한다. 코미는 기존 A의 부드러운 버전을 기준으로 사용한다.

`ai-service` 경로를 PYTHONPATH에 넣고, Seed-VC 체크아웃에서 `python -m uvicorn app.tts.runpod_worker:app --host 0.0.0.0 --port 8000 --limit-concurrency 2`를 실행한다. 8000은 워커 예시 포트다. 네트워크 주소는 배포 환경에서 설정한다. Uvicorn 프로세스는 GPU당 하나를 사용한다.

AI 서비스 실행 환경에 `GMS_API_KEY`, `TTS_GMS_URL`(GMS Gemini Interactions 주소), `TTS_GMS_MODEL`(실험값 `gemini-3.8-flash-lite-tts`), `TTS_GMS_VOICE`(실험값 `Kore`), `TTS_RUNPOD_URL`(워커의 전체 `/convert` 주소), `TTS_RUNPOD_TOKEN`을 설정한다. 서버(`/tts`)와 CLI 모두 `.env` 또는 프로세스 환경변수에서 읽는다. 항목 설명은 `.env.example` 10절에 있다.

```powershell
python -m app.tts --voice-id niah_voice --emotion worried --text "오늘 많이 힘들었겠다." --output niah.wav
```

CLI는 AI 서비스 폴더에서 실행한다. 오류는 호출 단계와 코드로 표시된다. 새 문장에서는 GMS 원본의 억양을 기반으로 재합성하므로 기존 수동 보정 샘플과 청취 품질을 비교해야 한다.

합성 호출에는 저장된 AI 답변의 대사와 같은 답변의 감정 값을 전달한다. 채팅 계약은 `neutral`, `happy`, `surprised`, `worried`, `shy`를 사용한다. 누락된 값과 알 수 없는 값은 기본 말투로 처리한다. 감정은 대사 본문과 분리해 GMS의 `speech_metadata.style`에 넣는다. RunPod는 이 WAV를 받아 음색을 변환한다.

## 아야·코미 OpenVoice 설정 · S15P31C109-375

워커가 쓰는 Python 환경에서 OpenVoice V2의 `openvoice.api`를 import할 수 있게 설치한다. `TTS_OPENVOICE_MODEL_DIR`에는 V2 converter의 `config.json`과 `checkpoint.pth`가 있는 절대 경로를 지정한다. OpenVoice 모델은 첫 변환 시 CPU에서 한 번 로드한다. Seed-VC가 필요한 니아의 기존 설정과 워커 실행 경로는 유지한다.

`TTS_VOICE_PROFILES`의 기존 JSON에서 아래 두 항목만 교체하고, 참조 경로는 워커에 올린 파일의 실제 경로로 바꾼다. 니아를 포함한 나머지 프로필은 운영 값을 유지한다. OpenVoice 프로필에는 WORLD 음높이 재합성과 `soft_delivery`를 적용하지 않는다. `backend`를 생략하면 기존 Seed-VC 경로를 사용한다.

```json
{
  "ayaa_voice": {"backend": "openvoice", "reference": "/workspace/tts-data/ayaa-310-review/ref-13-23.wav"},
  "komi_voice": {"backend": "openvoice", "reference": "/workspace/tts-data/komi-311-aZJQeq/ref-42.wav"}
}
```

AI 서비스의 `TTS_GMS_VOICE_STYLES`는 `.env.example`의 음성 ID별 JSON을 참고한다. 아야는 여유 있는 발화, 코미는 평소보다 살짝 빠르고 발랄한 발화를 지시한다. 이 설정에 포함되지 않은 니아는 기존 Gemini 프롬프트를 사용한다. 서버와 CLI는 같은 설정을 사용한다.

## 코미 A 기존 Seed-VC 실험 · S15P31C109-311

코미 클리어 보컬의 42~48초 참조를 사용한다. 워커의 기존 `TTS_VOICE_PROFILES` JSON에 `komi_voice` 항목을 추가한다. 아래 경로는 비교에 사용한 RunPod 파일이다. 배포 시 워커가 읽을 수 있는 경로로 설정한다.

```json
{"komi_voice":{"reference":"/workspace/tts-data/komi-311-aZJQeq/ref-42.wav","soft_delivery":true}}
```

`soft_delivery`는 음높이와 길이를 유지하며 센 자음과 말끝의 강세를 낮춘다. 코미 A에는 `pitch_hz`를 지정하지 않는다.

승인한 비교 샘플은 개인 작업 공간의 `output/komi-tts-311/komi-A-soft-delivery.wav`에 보관한다. 두 음성 모두 실제 앱 재생 API를 연결한 뒤에는 새 답변으로 다시 검증한다.

```powershell
python -m app.tts --voice-id komi_voice --text "오늘 뭐 했어? 나는 아까 네 생각났어." --output komi.wav
```

## 아야 기존 Seed-VC 실험 · S15P31C109-310

아야 원본 보컬 13~23초를 Seed-VC v2의 음색 참조로 사용했다. Gemini 낭독은 낮고 나른하되 평소 대화 속도로 읽고, 자음에 힘을 빼고 문장 끝을 부드럽게 내리는 방향으로 잡았다.

배포할 때 `TTS_VOICE_PROFILES`에 `ayaa_voice`를 추가하고, `reference`를 워커에 올린 실제 WAV 경로로 지정한다.

- 짧은 대사 “오늘 뭐 했어?”의 청취 기준은 개인 작업 공간의 `output/ayaa-tts-310/ayaa-warm-gentle-fall.wav`이다.
- 긴 대사 “오늘 뭐 했어? 나랑 조금 더 얘기할래?”의 청취 기준은 `output/ayaa-tts-310/ayaa-warm-invite-gentle-fall.wav`이다. 두 번째 문장의 강세를 줄이고 끝음을 완만하게 내렸다.

두 파일 모두 끝음 보정 폭은 최대 약 0.38반음이다. 이 보정은 청취용 WAV에 적용했다. 새 대사 합성 워커에 아야 프로필과 말투 설정을 연결한 뒤 앱에서 다시 확인한다.
