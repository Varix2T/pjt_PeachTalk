# 피치톡 시스템 아키텍처 (현재 기준: v5, 2026-11-05)

다이어그램:
- `architecture_latest.png` — 시스템 전체 구성 (**v3 그림 그대로, 2026-10-21**). v4·v5에서 바뀐 Redis 컨테이너·토스페이먼츠·메인 API→S3·기억 워커 컨테이너는 아직 그림에 없다 (아래 "그림에 없거나 미확정인 것" 참고)
- `chat-flow_latest.png` — 채팅 한 번의 처리 흐름 (v3, 2026-10-21). 메인 API 8단계 · FastAPI 6단계 · 스키마별 읽기·쓰기 · 정상/차단 분기. 3단계 "답변 생성 중 체크"와 플랜 한도 검증은 아직 구현 전(215·222)

## 한눈에 보기

AWS EC2 한 대에 Docker Compose로 컨테이너 7개를 올린다. 클라이언트는 팬용 React Native 앱과 관리자용 브라우저 두 가지이며, 모든 요청은 nginx를 거친다.

```
RN 앱(팬) ──HTTPS──▶ nginx ──/api──▶ Spring Boot(메인 API) ──대화 요청──▶ FastAPI(AI)
브라우저(관리자) ─HTTPS─▶ nginx ──/admin─▶ 관리자 웹(React 정적 파일)

Spring Boot(배치) ──계획 생성──▶ FastAPI(AI)
Spring Boot(배치) ──푸시 발송──▶ FCM ──▶ 앱

메인 API · 배치 ──▶ PostgreSQL(public 스키마)
메인 API ──▶ Redis(Refresh Token 저장, 채팅 잠금 예정)
메인 API ──▶ S3(회원 프로필·배경 이미지)
메인 API ──▶ 토스페이먼츠(빌링키 발급·자동결제)
FastAPI ──▶ PostgreSQL(ai 스키마, pgvector)
FastAPI ──▶ SSAFY GMS(LLM 중계) / TTS API / S3(mp3 업로드)
기억 워커(ai-worker) ──memory_jobs 집기·기억 저장──▶ PostgreSQL(ai 스키마)
기억 워커(ai-worker) ──게이트·추출·임베딩──▶ SSAFY GMS
Jenkins ──테스트·이미지 빌드──▶ EC2 (배포 단계는 구성 중)
```

## 구성 요소

### EC2 내부 컨테이너

| 컨테이너 | 기술 | 역할 |
| --- | --- | --- |
| nginx | nginx | 리버스 프록시. `/api`는 메인 API, `/admin`은 관리자 웹 정적 파일. **서버용 Compose(`infra/deploy/`)에는 아직 없다** |
| 메인 API 서버 | Spring Boot | 회원·인증(RS256 JWT), 채팅(메시지 길이 검증 → 메시지 저장 → 페르소나·최근 대화 이력을 담아 FastAPI에 대화 요청 → 답변 저장 또는 차단 결과로 메시지 상태 변경), 플랜·구독·결제(토스페이먼츠 빌링키), 회원 이미지 S3 업로드, 관리자 API(예정). `public` 스키마 저장·조회 |
| 배치 서버 | Spring Boot + Spring Batch | 선제발화 계획 생성·저장, FastAPI에 메시지 생성 요청, FCM 푸시 발송. **코드 없음(예정)** |
| AI 서비스 | FastAPI (Python) | 요청으로 받은 페르소나·대화 이력으로 답변 생성(SSAFY GMS 경유 LLM 호출)과 감정 메타데이터 분리, AI 입력·출력 안전성 검사와 차단 여부 판단, 장기기억 검색과 기억 추출 작업 등록(`ai` 스키마, pgvector. 추출·저장은 아래 기억 워커가 처리), TTS 호출 후 mp3를 S3에 업로드(후속). `public` 스키마는 읽지 않는다 |
| 기억 워커 | FastAPI와 같은 이미지, `python -m app.memory.jobs` (Compose 서비스 `ai-worker`) | `ai.memory_jobs` 큐에서 작업을 집어 기억 추출(게이트·추출 LLM, SSAFY GMS 경유)·임베딩·저장을 응답 뒤 비동기로 처리. 같은 `ai.env`를 읽고 `ai` 스키마만 쓴다. 외부 포트 없음. 별도 컨테이너로 두는 이유: 같은 프로세스에서 돌리면 기억 저장 1건마다 동기 임베딩·DB 쓰기가 요청 처리를 2.5~4.4초 막는다(236 실측). 워커가 멈춰도 채팅은 되고 작업은 쌓였다가 다시 처리된다 |
| DB | PostgreSQL + pgvector | `public` 스키마(회원·약관·캐릭터·그룹·대화·메시지·플랜·구독·결제·빌링키, 메인 API 소유. Flyway)와 `ai` 스키마(장기기억·임베딩·기억 작업 큐, FastAPI 소유. Alembic)를 한 DB에서 관리 |
| Redis | Redis 7 | 메인 API의 Refresh Token 저장(키 `refresh:{memberId}:{tokenId}`, TTL 14일). 채팅 중복 요청 잠금(`chat:lock:{conversationId}`, 215)은 예정. Redis가 없으면 가입·로그인·재발급·로그아웃이 503 |

관리자 웹(React)은 별도 서버 없이 빌드된 정적 파일을 nginx가 `/admin`으로 서빙한다.

### 외부 서비스

| 서비스 | 호출 주체 | 용도 |
| --- | --- | --- |
| SSAFY GMS (LLM 중계) | FastAPI, 기억 워커 | 캐릭터 답변 생성은 OpenAI Responses(`gpt-6.1-sol`, 기본) 또는 Anthropic Messages(`claude-sonnet-4-6`)를 설정으로 선택. 입력·출력 안전성 검사는 별도 모델(`gpt-5.6-luna`, Chat Completions)의 LLM 판정. 기억 임베딩은 `text-embedding-3-small` |
| TTS API | FastAPI | 캐릭터별 음성 합성 (후속) |
| S3 | 메인 API (회원 프로필·배경 이미지), FastAPI (음성 mp3, 후속), 앱 (URL 조회·재생) | 이미지·음성 파일 저장. DB에는 키만 저장 |
| 토스페이먼츠 | 메인 API | 카드 등록창의 `authKey`로 빌링키 발급 → 빌링키로 자동결제. 연결부(`PaymentGateway`)를 분리해 `fake`/`toss`를 설정으로 바꾸며, 인앱결제 등 다른 수단은 구현체 추가로 확장 |
| FCM | 배치 서버 | 선제발화 푸시 알림 (예정) |
| Jenkins | - | GitLab 소스 테스트·Docker 이미지 빌드(EC2의 Jenkins). EC2 컨테이너 교체(배포)는 아직 수동이며 자동 배포 단계는 구성 중 |

## 주요 흐름

1. 채팅 (그림: `chat-flow_latest.png`): 앱 → nginx `/api` → 메인 API가 토큰으로 사용자 확인 → 메시지 길이(500자)·`clientMessageId` 검증 (플랜 일일 한도 검증과 "답변 생성 중이면 거절"은 예정, 222·215) → 사용자 메시지 저장 → 최근 20턴(메시지 40개, 차단 메시지 제외) 대화 이력과 캐릭터 페르소나(그룹 배경 + 캐릭터 프로필)를 `public`에서 조회 → FastAPI `POST /chat`(아래 계약) → FastAPI가 AI 입력 안전성 검사 → `ai.memory_jobs`에 기억 추출 작업 등록 → `ai` 스키마에서 관련 기억 검색 → 프롬프트 조립 → SSAFY GMS 경유 LLM 호출 → 답변에서 감정(emotion) 분리 → AI 출력 안전성 검사 → 답변 또는 차단 판단을 반환 (기억 추출·저장은 응답 후 별도 컨테이너의 기억 워커가 `memory_jobs`를 집어 비동기로 처리) → 메인 API가 정상 답변이면 AI 메시지(본문·감정)를 저장해 200으로 응답하고, 입력 차단이면 사용자 메시지를 `BLOCKED`로 바꾸고 400 `MESSAGE_BLOCKED`, 출력 차단이면 답변을 저장하지 않고 502 `AI_REPLY_BLOCKED`, 시간 초과면 504 `AI_TIMEOUT`, 그 밖의 FastAPI 오류는 502 `AI_SERVICE_ERROR`로 응답. TTS 합성·S3 업로드는 이 흐름에 포함하지 않으며 나중에 별도로 붙인다.
2. 인증: 가입(multipart, 생일·약관 동의 필수) → 로그인 시 Access Token(RS256, 30분)·Refresh Token(14일, Redis 저장) 발급 → Access 만료 시 401 `ACCESS_TOKEN_EXPIRED` → `POST /auth/reissue`로 회전 재발급. 로컬은 JWT 키를 비우면 임시 키를 만들고, 서버는 `JWT_PRIVATE_KEY`·`JWT_PUBLIC_KEY`가 없으면 기동하지 않는다.
3. 구독·결제: 앱이 `GET /plans`로 플랜(FREE·PRO·MAX, 월 요금·일일 한도)을 받음 → `POST /payments/orders`로 주문 생성 → 토스 카드 등록창 → `POST /subscriptions`(새 카드 `authKey` 또는 저장 카드 `cardId`) → 메인 API가 빌링키 발급·첫 결제·구독 시작 → `GET /subscriptions/me`. 빌링키는 AES-256-GCM으로 암호화해 저장(`BILLING_KEY_SECRET`). 자동 갱신 스케줄러·해지·한도 차감은 진행 중(222·225·226).
4. 선제발화: 배치 서버가 일정·기억을 바탕으로 계획을 생성·저장 → FastAPI에 메시지 생성 요청 → FCM으로 푸시 → 앱이 알림을 눌러 해당 대화로 이동. (예정)
5. 관리자: 브라우저 → nginx `/admin` 정적 파일 → 관리자 웹이 메인 API를 호출해 캐릭터·회원·대화·구독·신고 현황을 관리. (예정)

### 메인 API ↔ FastAPI 대화 계약 (S15P31C109-118, camelCase)

```
POST /chat
요청: { userId, characterId,
        message: { id, role: "user", text(≤4000), createdAt(시간대 포함 ISO 8601) },
        history: [ { id, role: "user"|"assistant", text, createdAt } … ] (≤40개, id 오름차순, 현재 메시지보다 이전, 차단 메시지 제외),
        persona: { name, profile(그룹 배경 + 캐릭터 프로필), version } }
응답 200: { result: "ANSWER", answer: { text, emotion: neutral|happy|shy|worried|surprised|null } }
      또는 { result: "BLOCKED", blocked: { stage: "INPUT"|"OUTPUT", code, message } }
오류: { code, message } — 422 VALIDATION_ERROR, 503 PERSONA_NOT_CONFIGURED·MEMORY_JOB_UNAVAILABLE, 504 PERSONA_TIMEOUT, 502 PERSONA_UPSTREAM_ERROR
```

메인 API는 연결 3초·읽기 30초로 기다리며(`peachtalk.ai.*`), `AI_CLIENT=fake`면 FastAPI 없이 가짜 답변을 쓴다. 메시지·대화 ID는 안정 식별자이며 FastAPI는 이를 기억 작업 키로 쓴다. 재시도 때 같은 메시지 ID를 다시 보내야 기억 작업이 중복되지 않는다 (216).

## 설계 규칙

- 모든 기능은 외부 IP 캐릭터를 추가할 수 있도록 확장 가능하게 만든다. 캐릭터 정보(이름·이미지·페르소나·음성 설정)는 코드에 하드코딩하지 않고 DB에서 관리하며, 관리자 웹에서 등록·수정한다. (CLAUDE.md 규칙)
- 모델 호출은 FastAPI 안에서 별도 연결부로 분리해 LLM·TTS 제공업체를 설정으로 바꿀 수 있게 한다. 결제·이미지 저장소·AI 호출도 메인 API에서 같은 방식(`fake`/실제 구현체를 설정으로 선택)이다.
- 메인 API와 FastAPI가 같은 DB를 쓰지만 스키마로 소유를 나눈다. `public`은 메인 API·배치 서버만 읽고 쓰며, FastAPI는 `ai` 스키마만 읽고 쓴다. FastAPI가 필요한 `public` 데이터(페르소나·대화 이력 등)는 메인 API가 요청에 담아 전달한다. 결합도를 낮추고 책임을 분리하기 위한 규칙이다.
- 검증 책임 분리: 서비스 이용 정책 검증(사용자 플랜 권한, 메시지 길이 등)은 메인 API가, AI 입력·출력 안전성 검증(부적절한 AI 요청, 프롬프트 공격, 부적절한 응답)은 FastAPI가 맡는다. 차단 여부는 FastAPI가 판단하고, 메인 API는 그 결과를 받아 메시지 상태를 변경한다.
- 앱 ↔ 메인 API, 메인 API ↔ FastAPI의 JSON 필드는 모두 camelCase다. 오류 본문은 `{ code, message }`로 통일한다.

### 테이블별 읽기·쓰기 주체

| 데이터 | 쓰기(등록·수정) | 읽기 |
| --- | --- | --- |
| 캐릭터·그룹·페르소나 | 메인 API(관리자 API 경유, 지금은 Flyway 시드) | 메인 API (FastAPI에는 요청으로 전달) |
| 회원·약관 동의·플랜·구독·결제·빌링키 | 메인 API | 메인 API |
| Refresh Token (Redis) | 메인 API | 메인 API |
| 대화 메시지 | 메인 API(사용자 메시지·AI 답변·감정·차단 상태 모두) | 메인 API (FastAPI에는 요청으로 전달) |
| 장기기억·임베딩·기억 작업 큐(`ai` 스키마, pgvector) | FastAPI(작업 등록), 기억 워커(추출·저장) | FastAPI(답변 전 조회), 기억 워커 |
| 선제발화 계획 | 배치 서버 | 배치 서버 (저장 경로는 미확정, 아래 참고) |

## 아직 그림에 없거나 미확정인 것

- 전체 구성 그림(`architecture_latest.png`)은 v3 그대로다. Redis 컨테이너, 기억 워커 컨테이너(ai-worker → ai 스키마·GMS), 메인 API→S3, 결제 API→토스페이먼츠, Jenkins 배포 단계 미구현을 반영해 다시 그려야 한다.
- nginx·도메인·HTTPS: 서버용 Compose(`infra/deploy/`)에 nginx 서비스와 외부 포트가 없고 인프라 스토리에도 없다. 이게 없으면 EC2에 서비스를 올려도 앱이 접속할 수 없다.
- 채팅 이용 정책 중 미구현: 플랜 일일 한도 차감(222), 답변 생성 중 거절(215), 같은 메시지 재시도 중복 방지(216).
- 장기기억 운영: 기억 작업 등록 실패 시 채팅 처리 정책(235, 지금은 채팅 전체가 502), 회원 탈퇴 알림 계약(85, 지금은 `AI_MEMBER_EVENT_CLIENT=fake`).
- 금칙어 검사가 서비스 이용 정책(메인 API)과 AI 안전성 검사(FastAPI) 중 어느 쪽인지. 지금은 양쪽 모두 사전식 금칙어 검사가 없고 FastAPI의 LLM 판정만 있다.
- 선제발화 메시지의 저장 경로. 배치 서버가 DB에 직접 쓰는지, 메인 API를 거치는지 미확정.
- TTS 합성·음성 mp3 S3 저장, 관리자 웹·API, 신고 테이블.
- 앱 배포 경로(APK 빌드·내부 배포)는 그림에 없다.

## 변경 이력

| 버전 | 일자 | 내용 |
| --- | --- | --- |
| v1 | 2026-10-19 | 최초 초안. 앱 확정 이후 구성: nginx · Spring Boot ×2 · FastAPI · PostgreSQL+pgvector, 외부 LLM/TTS/S3/FCM/결제 API, Jenkins 배포 |
| v2 | 2026-10-20 | 캐릭터 페르소나는 FastAPI가 DB에서 직접 조회(메인 API는 ID와 입력값만 전달). 테이블별 읽기·쓰기 주체 표 추가. 그림은 v1 그대로(FastAPI→DB 화살표 라벨에 "페르소나 조회" 추가 필요) |
| v3 | 2026-10-21 | v2를 뒤집어 FastAPI는 `public`을 읽지 않고 `ai` 스키마만 사용. 페르소나·대화 이력은 메인 API가 요청에 담아 전달. 검증 책임 분리(이용 정책은 메인 API, AI 안전성·차단 판단은 FastAPI, 상태 변경은 메인 API). AI 답변 저장은 메인 API. 기억 추출·저장은 응답 후 비동기. LLM 호출은 SSAFY GMS 경유. 채팅 흐름에서 TTS 제외. 채팅 흐름 그림 `chat-flow_latest.png` 추가. 전체 구성 그림도 v3로 다시 그림(DB를 public·ai 스키마로 분리, 메인 API→FastAPI 요청 내용 표기, SSAFY GMS·AI 모델 표기, TTS·S3는 후속으로 점선) |
| v4 | 2026-11-02 | 구현 기준으로 정리. 메인 API↔FastAPI `/chat` 계약(118) 확정·실연동 성공. 차단·실패를 HTTP 오류 코드로 앱에 전달. 결제 수단은 토스페이먼츠 빌링키 자동결제(인앱결제 아님). Redis 컨테이너(Refresh Token) 추가. S3는 메인 API(회원 이미지)도 사용. LLM·가드레일·임베딩 모델 표기. 인증·구독 흐름 추가. 미구현(nginx·한도·잠금·배치·관리자·TTS)을 "미확정" 목록에 명시. 그림은 v3 그대로 |
| v5 | 2026-11-05 | 기억 워커를 별도 컨테이너 `ai-worker`(같은 AI 이미지, `python -m app.memory.jobs`)로 확정·EC2 적용(236). 컨테이너 6→7개. 근거: 같은 프로세스는 기억 저장마다 요청 처리를 2.5~4.4초 막음(`ai-service/eval/results/worker-run-mode-2026-11-05.md`). 읽기·쓰기 주체 표에 워커 추가. 그림은 v3 그대로 |

구버전은 `archive/`에 md·png 한 쌍으로 보관한다. 새 버전을 만들 때는 현재 `architecture_latest.*`를 `archive/architecture_vN.*`로 옮긴 뒤 교체한다. 채팅 흐름 그림이 바뀌면 `chat-flow_latest.png`를 `archive/chat-flow_vN.png`로 같은 방식으로 보관한다.
