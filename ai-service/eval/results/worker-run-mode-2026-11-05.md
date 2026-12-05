# 기억 워커 실행 형태 결정: 같은 프로세스 vs 별도 프로세스 (S15P31C109-236, 2026-11-05)

워커(`memory_jobs`를 집어 추출·저장하는 루프)를 FastAPI 프로세스 안에서 돌릴지(`MEMORY_WORKER_ENABLED=true`), 별도 프로세스(`python -m app.memory.jobs`)로 돌릴지 실측으로 정한 기록. 담당: 윤성용. 서비스 코드 수정 없음.

**결론: 별도 프로세스.** 같은 프로세스는 기억을 저장하는 작업 하나마다 이벤트 루프를 **2.5~4.4초** 막아 그 사이 들어온 모든 요청(채팅 포함)이 그만큼 늦어진다. 별도 프로세스는 같은 작업 중에도 FastAPI 응답이 최대 10ms였다.

## 1. 문제와 측정 방법

워커 코드를 읽으면 게이트·추출 LLM 호출은 비동기(`await`, `httpx.AsyncClient`)라 루프를 막지 않는다. 임베딩 호출(`httpx.Client`, 동기)과 DB 접근만 동기다. 그래서 "막히긴 하는데 얼마나"를 재야 했다.

두 가지로 쟀다 (`eval/worker_overlap_check.py`, 집계 함수 단위 테스트 4개).

1. **탐침**: `GET /health`(DB·LLM 없음)를 50ms 간격으로 계속 부른다. 루프가 막히면 이 응답이 늦어진다. 막힌 시간을 직접 보는 지표.
2. **채팅 B**: 추출이 도는 동안 다른 캐릭터로 실제 `/chat`(Spring 경유)을 보내 왕복을 잰다. 답변 모델 시간(5~7초)이 섞여 잡음이 커서 참고용.

조건: dev `825ba55`. Spring `AI_CLIENT=fastapi`. FastAPI `.env` GMS 설정 그대로(답변·추출 claude-sonnet-4-6 anthropic, 게이트 gpt-5.6-luna openai, 임베딩 text-embedding-3-small). 기억 메시지 A는 캐릭터 2(기억 0건에서 시작, 라운드마다 2건씩 늘어남), 채팅 B는 캐릭터 1. 3라운드. GMS 호출 약 45회.

## 2. 같은 프로세스 (`MEMORY_WORKER_ENABLED=true`)

탐침 (막힘 = 100ms 초과):

| 단계 | n | p50 | p95 | max | 막힘 횟수 |
| --- | --- | --- | --- | --- | --- |
| 워커 쉴 때 | 298 | 4ms | 7ms | 65ms | 0 |
| 채팅 B만 (워커 쉴 때) | 361 | 4ms | 7ms | 157ms | 3 |
| 추출 중 (라운드 1~3 합) | 448 | 3ms | 7ms | **4,423ms** | 11 |

추출 중 막힘의 내역은 두 종류다.

- 150~376ms짜리 2~3번: 작업 집기(DB)·게이트 전후의 동기 구간.
- **2,527 · 4,406 · 4,423ms짜리 1번**: 작업이 `done`이 되기 직전. 작업 `result`의 단계별 시간과 맞춰 보면 게이트 1.5~2.3초(비동기) → 추출 4.6~5.4초(비동기) → **동기 꼬리 2.5~4.4초** = 기억 2건 임베딩(한 건 0.7~2초, `httpx.Client`) + 적용 DB 쓰기. 이 꼬리가 루프를 통째로 막는다.

(스크립트의 첫 판에서는 탐침 응답이 돌아온 시점의 단계로 표를 매겨 이 세 건이 "between"으로 찍혔다. 세 건 모두 작업 완료 0.2초 안에 끝났으므로 추출 단계의 것이다. 스크립트는 요청을 보낸 시점의 단계로 매기도록 고쳤다.)

채팅 B 왕복: 워커 쉴 때 6,121 · 6,784 · 5,658ms, 추출 중 5,678 · 5,032 · 5,851ms. 차이 없음. **운이 좋았을 뿐이다.** 세 번 모두 B가 동기 꼬리가 시작되기 전에 끝났다. 꼬리 안에 들어온 요청은 탐침처럼 최대 4.4초를 기다린다.

작업 단계별 시간 (`memory_jobs.result.usage`):

| 작업 | 게이트 | 추출 | 동기 꼬리(추정) | 집기→done |
| --- | --- | --- | --- | --- |
| 294 (라운드 1) | 1,839ms | 4,635ms | ~3.9s | 12.2s |
| 296 (라운드 2) | 2,334ms | 5,422ms | ~4.4s | 13.4s |
| 298 (라운드 3) | 1,469ms | 4,630ms | ~2.5s | 9.6s |

## 3. 별도 프로세스 (`python -m app.memory.jobs`)

FastAPI는 워커 끄고 띄우고, 워커는 같은 `.env`로 따로 실행. 기억 메시지 1건(캐릭터 2, 기억 6건 있는 상태).

| 항목 | 값 |
| --- | --- |
| 작업 300 | 응답 뒤 `queued` → 0.5초 뒤 `running` → 9.7초 뒤 `done`. 임베딩 3회(기억 6건 > 5건이라 후보 검색용 1회 + 새 기억 2회) |
| FastAPI 탐침 (추출 중) | n=204, p50 4ms, p95 7ms, **max 10ms**, 막힘 0 |
| 워커 로그 | `기억 워커 시작 (주기 2.0s)` · `작업 300 완료 (시도 1)` 표준 출력에 찍힘(`logging.basicConfig`). 같은 프로세스일 때는 uvicorn 기본 로깅에 이 줄이 안 나온다(-262 발견 1) |

## 4. 비교와 결정

| | 같은 프로세스 | 별도 프로세스 |
| --- | --- | --- |
| 채팅 지연 | 기억 저장 작업마다 **2.5~4.4초** 전체 막힘. 동시 사용자가 늘면 작업 수만큼 반복 | 0 (max 10ms) |
| 설정 | `MEMORY_WORKER_ENABLED=true` 한 줄 | compose 서비스 1개 추가 (같은 이미지, `command` 다름) |
| 로그·운영 | 워커 로그 안 보임. 재시작·장애가 채팅과 묶임 | 로그 따로, 재시작 따로. 워커가 죽어도 채팅은 산다 (작업은 쌓였다가 다시 처리) |
| 지금 상태 | -262에서 동작 확인 | 이번에 1건 처리 확인 |

**결정: 별도 프로세스.** 근거 한 줄: 같은 프로세스는 기억 1건당 1~2초짜리 동기 임베딩이 루프를 막아 채팅이 최대 4.4초 늦어지고, 별도 프로세스는 0이다. 설정 한 줄의 편의보다 사용자 체감 지연이 크다.

같은 프로세스를 살리려면 동기 꼬리(임베딩·적용)를 `asyncio.to_thread`로 빼야 한다. 그러면 지연은 사라지지만 로그·재시작 분리는 여전히 안 되므로, 그 작업은 지금 하지 않고 아래 후속으로 뺀다.

## 5. 인프라(김채원)에 전달할 것

서버 compose(`infra/deploy/compose.application.yaml`)에 `ai`와 같은 이미지로 서비스 하나를 더 둔다. 제안 (적용은 인프라 담당):

```yaml
  ai-worker:
    image: ${AI_IMAGE:?AI_IMAGE를 지정해야 합니다}
    pull_policy: never
    restart: unless-stopped
    command: ["python", "-m", "app.memory.jobs"]
    environment:
      APP_ENV: prod
      APP_TIMEZONE: Asia/Seoul
    volumes:            # ai와 같은 ai.env
      - type: bind
        source: /srv/peachtalk/secrets/services/ai.env
        target: /app/.env
        read_only: true
        bind:
          create_host_path: false
    networks: [data]    # 외부 포트 없음. GMS 호출은 밖으로 나가야 하므로 egress 허용 필요
    depends_on:
      db:
        condition: service_healthy
    logging: { driver: json-file, options: { max-size: "10m", max-file: "3" } }
```

- `ai` 서비스는 `MEMORY_WORKER_ENABLED`를 **두지 않는다**(기본 false). 두 곳에서 다 돌면 같은 작업을 두 워커가 나눠 집는데(SKIP LOCKED) 동작은 하지만 의미가 없다.
- `ai.env`에 있어야 하는 항목 (워커는 `ai`와 같은 파일을 읽으므로 추가 파일 없음):

| 항목 | 용도 | 비고 |
| --- | --- | --- |
| `DATABASE_URL` | ai 스키마 | 이미 있음 |
| `GMS_API_KEY`, `GMS_BASE_URL` | 모든 GMS 호출 | -170/-172에서 주입 예정 |
| `GMS_MODEL`, `GMS_CHAT_URL`, `GMS_PROTOCOL` | 답변 모델. 추출(`MEMORY_EXTRACT_*`를 비우면)도 이 값을 씀 | 페르소나 담당 값 그대로 |
| `MEMORY_GATE_MODEL`, `MEMORY_GATE_CHAT_URL`, `MEMORY_GATE_PROTOCOL` | 게이트(luna, openai) | 로컬 `.env`와 같은 세 줄 |
| `EMBEDDING_MODEL`, `EMBEDDING_URL` | 임베딩 | 기본값(text-embedding-3-small, `GMS_BASE_URL`/embeddings)이면 생략 가능 |
| `MEMORY_WORKER_INTERVAL_SECONDS` | 주기 | 기본 2초, 생략 가능 |

- 워커를 띄우기 전에 서버 DB가 Alembic **0005**여야 한다(`ai-service`에서 `alembic upgrade head`). 적용 주체(ai 컨테이너 시작 시 자동인지, 배포 절차의 수동 단계인지)는 인프라 절차에 맞춘다.
- 확인 방법: `docker compose logs ai-worker`에 `기억 워커 시작`이 보이고, 채팅 한 번 뒤 `작업 N 완료`가 찍히면 된다. 서버 적용 확인은 -172 진행에 맞춰 따로 한다.

## 6. 후속 (티켓 제안, 아직 안 만듦)

- **채팅 경로의 동기 임베딩.** 기억이 10건을 넘으면 `/chat`의 조회가 질문을 임베딩하는데(`service.py` 의미 검색) 그 호출도 `httpx.Client`라 그 요청만이 아니라 **같은 프로세스의 다른 요청까지** 0.7~2초 막는다. 워커를 분리해도 이건 남는다. `asyncio.to_thread`나 `AsyncClient`로 바꾸는 작은 변경. -238의 "임베딩 지연이 그대로 답변 지연" 항목과 같은 뿌리.
- 같은 프로세스 모드를 남겨 둘 거면 적용 단계도 같은 방식으로 빼야 한다. 로컬 개발 편의용으로만 쓰면 안 해도 된다.

## 7. 한계

- 내 PC·GMS 상태 하나의 관측값. 임베딩 0.7~2초는 GMS 응답 편차가 크다.
- 같은 프로세스 3라운드(작업당 기억 2건), 별도 프로세스 1건. 동작 사례지 분포가 아니다.
- 워커가 죽었을 때 복구(lease 회수), 워커 2개 동시 실행은 안 봤다(-264).
- 채팅 B가 동기 꼬리와 실제로 겹친 사례는 없다. "최대 4.4초 늦어진다"는 탐침에서 추론한 것이다.

## 파일

- 측정 도구: `eval/worker_overlap_check.py`, 단위 테스트 `tests/test_eval_worker_overlap.py`
- 원본: `eval/results/worker-overlap-2026-11-05.json` (git 제외, 탐침 1,900건 포함)
- 끝난 뒤 memberId=2의 `ai.memory_jobs`·`ai.memory_events` 행 정리
