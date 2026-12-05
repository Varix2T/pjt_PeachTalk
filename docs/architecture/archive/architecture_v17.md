# 피치톡 시스템 아키텍처 (현재 기준: v17, 2026-11-16)

다이어그램:
- `architecture_latest.png` — 시스템 전체 구성 (**v3 그림 그대로, 2026-10-21**). v4~v8에서 바뀐 Redis 컨테이너·토스페이먼츠·메인 API→S3·기억 워커 컨테이너·배치 서버의 실제 연결(Redis 잠금, FastAPI `/proactive`·`/memory/schedules`, `batch` 스키마, FCM 푸시)·비공개 S3를 메인 API가 중계하는 이미지·음성 조회·TTS 경로(메인 API → FastAPI `/tts` → S3 WAV)는 아직 그림에 없다 (아래 "그림에 없거나 미확정인 것" 참고)
- `chat-flow_latest.png` — 채팅 한 번의 처리 흐름 (v3, 2026-10-21). 메인 API 8단계 · FastAPI 6단계 · 스키마별 읽기·쓰기 · 정상/차단 분기. 3단계 "답변 생성 중 체크"(215)와 플랜 한도 검증(222)은 구현됨

## 한눈에 보기

AWS EC2 한 대에 Docker Compose로 컨테이너 7개를 올린다. 클라이언트는 팬용 React Native 앱과 관리자용 브라우저 두 가지이며, 모든 요청은 nginx를 거친다.

```
RN 앱(팬) ──HTTPS──▶ nginx ──/api──▶ Spring Boot(메인 API) ──대화 요청──▶ FastAPI(AI)
브라우저(관리자) ─HTTPS─▶ nginx ──/admin─▶ 관리자 웹(React 정적 파일, admin-web 빌드 결과)
관리자 웹 ──/api/admin/**──▶ Spring Boot(메인 API)   (관리자만 허용 329. 캐릭터·회원·대화·구독·결제·대시보드 API 339~343, 캐릭터·그룹 신규 등록 357, 선제발화 계획·발송 내역 조회 362, 캐릭터 사진 올리기·정리 360, 포토카드 등록·등급·확률 381)

Spring Boot(배치) ──예정 일정 조회(/memory/schedules)──▶ FastAPI(AI)   (321)
Spring Boot(배치) ──선제발화 생성 요청(/proactive)──▶ FastAPI(AI)
Spring Boot(배치) ──푸시 발송──▶ FCM ──▶ 앱   (280. 앱은 FCM에서 받은 기기 토큰을 메인 API에 등록)

메인 API · 배치 ──▶ PostgreSQL(public 스키마)   배치 ──▶ PostgreSQL(batch 스키마: Spring Batch 실행 기록)
메인 API · 배치 ──▶ Redis(Refresh Token 저장 · 대화방 잠금 chat:lock)
메인 API ──▶ S3 비공개 버킷(회원 이미지 업로드·조회, 캐릭터 사진 업로드·조회 359·360, 포토카드 이미지 업로드·조회 380·381, 음성 WAV 조회) ──스트리밍──▶ 앱   (앱은 S3에 직접 접근하지 않음, 207)
메인 API ──음성 합성 요청(/tts)──▶ FastAPI(AI)   (314·315, 예정)
메인 API ──▶ 토스페이먼츠(빌링키 발급·자동결제)
FastAPI ──▶ PostgreSQL(ai 스키마, pgvector)
FastAPI ──▶ SSAFY GMS(LLM 중계) / TTS API / S3(음성 WAV 저장, 예정)
기억 워커(ai-worker) ──memory_jobs 집기·기억 저장──▶ PostgreSQL(ai 스키마)
기억 워커(ai-worker) ──게이트·추출·임베딩──▶ SSAFY GMS
Jenkins ──테스트·이미지 빌드──▶ EC2 (배포 단계는 구성 중)
```

## 구성 요소

### EC2 내부 컨테이너

| 컨테이너 | 기술 | 역할 |
| --- | --- | --- |
| nginx | nginx | 리버스 프록시. `/api`는 메인 API, `/admin`은 관리자 웹 정적 파일. **서버용 Compose(`infra/deploy/`)에는 아직 없다** |
| 메인 API 서버 | Spring Boot | 회원·인증(RS256 JWT), 채팅(메시지 길이 검증 → 메시지 저장 → 페르소나·최근 대화 이력을 담아 FastAPI에 대화 요청 → 답변 저장 또는 차단 결과로 메시지 상태 변경), 플랜·구독·결제(토스페이먼츠 빌링키), 회원 이미지 S3 업로드와 비공개 이미지 조회 API(`GET /api/images/{키}`, 권한 확인 후 S3에서 읽어 전달, 207. 회원 이미지와 캐릭터 사진 359), 음성 요청·조회 API(Pro·Max 권한·한도 확인 → FastAPI `/tts` → WAV 스트리밍, 314·315 예정), 푸시용 기기 토큰 등록·삭제와 알림 설정 API(`/api/members/me/push-tokens`·`/api/members/me/notification-settings`, 280), 관리자 API(`/api/admin/**`. 관리자만 허용하는 권한 확인(329), 캐릭터 조회·수정(339)과 캐릭터·그룹 신규 등록(357), 캐릭터 사진 올리기·정리(360), 회원 조회·이용 제한(340), 대화 조회(341), 구독·결제 현황 조회(342), 대시보드 집계(343), 선제발화 계획·발송 내역 조회(362), 포토카드 등록·등급·확률 설정(381). 아래 주요 흐름 5), 포토카드 획득 판정(379)과 사진첩 조회 API(`GET /api/photocards/me`, 380. 아래 주요 흐름 8). `public` 스키마 저장·조회 |
| 배치 서버 | Spring Boot + Spring Batch 6 (`backend/batch`) | 선제발화(캐릭터가 먼저 말 걸기). 스캔 잡(매시간, 스텝 2개): ① 일정 스텝(321): 최근 대화한 대화방마다 FastAPI `GET /memory/schedules`로 예정 일정을 읽어 일정 당일 아침(이른 일정은 전날 저녁)에 보낼 계획 저장 ② IDLE 스텝: 마지막 대화·마지막 선제발화 뒤 캐릭터별 N~M시간이 지난 대화방을 SQL로 골라 보낼 시각을 계산해 계획 저장. 계획은 `public.proactive_plans`. 발송 잡(매분 폴링, 시각 된 계획이 있을 때만): 대화방 잠금(Redis `chat:lock`) → 페르소나·최근 이력을 담아 FastAPI `POST /proactive` → 답을 ASSISTANT 메시지로 `public.messages`에 저장(SENT)하고 커밋 뒤 FCM 푸시(280) / 출력 차단이면 SKIPPED / 사용자 대화 중·FastAPI 실패면 CANCELED. 잡 실행 기록은 `batch` 스키마. HTTP 요청은 받지 않는다. Dockerfile·서버 compose는 예정. 설계 `backend/docs/proactive-message.md` |
| AI 서비스 | FastAPI (Python) | 요청으로 받은 페르소나·대화 이력으로 답변 생성(SSAFY GMS 경유 LLM 호출)과 감정 메타데이터 분리, AI 입력·출력 안전성 검사와 차단 여부 판단, 장기기억 검색과 기억 추출 작업 등록(`ai` 스키마, pgvector. 추출·저장은 아래 기억 워커가 처리), 음성 합성(`POST /tts`: 메인 API가 준 본문·`voiceId`로 TTS 호출 → WAV를 비공개 S3 `chat-audio/{characterId}/{messageId}.wav`에 저장 → 키 반환, 예정), 선제발화용 예정 일정 조회(`GET /memory/schedules`)와 발화 직전 확인(81), 선제발화 메시지 생성(`POST /proactive`, 305: 발화 직전 확인 뒤 생성·출력 안전성 검사. 348부터 SKIP으로 답하지 않고 항상 메시지를 만든다). `public` 스키마는 읽지 않는다 |
| 기억 워커 | FastAPI와 같은 이미지, `python -m app.memory.jobs` (Compose 서비스 `ai-worker`) | `ai.memory_jobs` 큐에서 작업을 집어 기억 추출(게이트·추출 LLM, SSAFY GMS 경유)·임베딩·저장을 응답 뒤 비동기로 처리. 같은 `ai.env`를 읽고 `ai` 스키마만 쓴다. 외부 포트 없음. 별도 컨테이너로 두는 이유: 같은 프로세스에서 돌리면 기억 저장 1건마다 동기 임베딩·DB 쓰기가 요청 처리를 2.5~4.4초 막는다(236 실측). 워커가 멈춰도 채팅은 되고 작업은 쌓였다가 다시 처리된다 |
| DB | PostgreSQL + pgvector | `public` 스키마(회원·약관·캐릭터·그룹·캐릭터 사진·대화·메시지·메시지 음성·플랜·구독·결제·빌링키·선제발화 계획·푸시 기기 토큰·포토카드(379), 메인 API 소유. Flyway)와 `ai` 스키마(장기기억·임베딩·기억 작업 큐, FastAPI 소유. Alembic), `batch` 스키마(Spring Batch 실행 기록 메타 테이블, 배치 서버 소유. 배치가 뜰 때 자동 생성)를 한 DB에서 관리 |
| Redis | Redis 7 | 메인 API의 Refresh Token 저장(키 `refresh:{memberId}:{tokenId}`, TTL 14일)과 대화방 잠금 `chat:lock:{conversationId}`(답변 생성 중 중복 요청 차단, 215. TTL 60초). 배치 발송 잡도 같은 키를 값 `proactive:{planId}`로 잡아 선제발화 생성 중 사용자 메시지와 섞이지 않게 한다(279). Redis가 없으면 가입·로그인·재발급·로그아웃·채팅이 503, 배치 발송은 그 계획이 실패 |

관리자 웹(React)은 별도 서버 없이 빌드된 정적 파일을 nginx가 `/admin`으로 서빙한다. 코드는 저장소 최상위 `admin-web/`에 있다(Vite + React + TypeScript + Ant Design, 337. 앱 `frontend/`와 의존성을 섞지 않는다). 기준 경로는 `/admin/`이고 빌드 결과는 `admin-web/dist`다. 서버에서는 같은 주소의 `/api`를 부르고, 로컬에서는 Vite 개발 서버가 `/api` 요청을 메인 API로 넘겨 주므로 메인 API에 CORS 설정을 두지 않는다. 서버에 올릴 때 필요한 것(빌드 명령·nginx 요구·정상 판정)은 `admin-web/docs/deploy-handoff.md`(338)에 있고, nginx의 `/admin` 연결은 인프라 160번이 맡는다(예정). 관리자 화면에 IP 제한은 두지 않고 로그인과 관리자 권한 확인으로만 막는다(2026-11-11 결정).

### 외부 서비스

| 서비스 | 호출 주체 | 용도 |
| --- | --- | --- |
| SSAFY GMS (LLM 중계) | FastAPI, 기억 워커 | 캐릭터 답변 생성(`/chat`)·선제발화 생성(`/proactive`, 305)은 OpenAI Responses(`gpt-6.1-sol`, 기본) 또는 Anthropic Messages(`claude-sonnet-4-6`)를 설정으로 선택. 입력·출력 안전성 검사는 별도 모델(`gpt-5.6-luna`, Chat Completions)의 LLM 판정. 기억 임베딩은 `text-embedding-3-small` |
| TTS API | FastAPI | 캐릭터별 음성 합성. 캐릭터 목소리는 `characters.voice_id`(메인 API가 요청에 담아 전달)로 고른다 (예정) |
| S3 (비공개 버킷) | 메인 API (회원 이미지 `members/`·캐릭터 사진 `characters/` 업로드·조회·삭제, 포토카드 이미지 `photocards/` 업로드·조회·삭제(380·381), 음성 `chat-audio/` 조회·삭제), FastAPI (음성 WAV `chat-audio/` 저장, 예정) | 이미지·음성 파일 저장. DB에는 키만 저장. 앱은 S3에 직접 접근하지 않고 메인 API 조회 API로 받는다(본인 것만, 207) |
| 토스페이먼츠 | 메인 API | 카드 등록창의 `authKey`로 빌링키 발급 → 빌링키로 자동결제. 연결부(`PaymentGateway`)를 분리해 `fake`/`toss`를 설정으로 바꾸며, 인앱결제 등 다른 수단은 구현체 추가로 확장 |
| FCM | 배치 서버(발송), 앱(기기 토큰 발급) | 선제발화 푸시 알림(280). 배치 서버가 Firebase Admin SDK로 직접 보낸다. 연결부(`PushClient`)를 분리해 `fake`/`fcm`을 설정(`PUSH_CLIENT`)으로 바꾸며, `fcm`이면 서비스 계정 키 파일(`FCM_SERVICE_ACCOUNT_FILE`)이 필요하다 |
| Jenkins | - | GitLab 소스 테스트·Docker 이미지 빌드(EC2의 Jenkins). EC2 컨테이너 교체(배포)는 아직 수동이며 자동 배포 단계는 구성 중 |

## 주요 흐름

1. 채팅 (그림: `chat-flow_latest.png`): 앱 → nginx `/api` → 메인 API가 토큰으로 사용자 확인 → 메시지 길이(500자)·`clientMessageId` 검증 → 플랜 일일 한도 확인(222) → 대화방 잠금 `chat:lock` 획득(이미 답변 생성 중이면 409 `CHAT_REPLY_IN_PROGRESS`, 배치가 선제발화 생성 중이면 409 `CHAT_PROACTIVE_IN_PROGRESS`, 215·279. 같은 `clientMessageId` 재시도면 저장된 답으로 응답, 216) → 사용자 메시지 저장 → 최근 20턴(메시지 40개, 차단 메시지 제외) 대화 이력과 캐릭터 페르소나(그룹 배경 + 캐릭터 프로필)를 `public`에서 조회 → FastAPI `POST /chat`(아래 계약) → FastAPI가 AI 입력 안전성 검사 → `ai.memory_jobs`에 기억 추출 작업 등록 → `ai` 스키마에서 관련 기억 검색 → 프롬프트 조립 → SSAFY GMS 경유 LLM 호출 → 답변에서 감정(emotion) 분리 → AI 출력 안전성 검사 → 답변 또는 차단 판단을 반환 (기억 추출·저장은 응답 후 별도 컨테이너의 기억 워커가 `memory_jobs`를 집어 비동기로 처리) → 메인 API가 정상 답변이면 AI 메시지(본문·감정)를 저장해 200으로 응답하고, 입력 차단이면 사용자 메시지를 `BLOCKED`로 바꾸고 400 `MESSAGE_BLOCKED`, 출력 차단이면 답변을 저장하지 않고 502 `AI_REPLY_BLOCKED`, 시간 초과면 504 `AI_TIMEOUT`, 그 밖의 FastAPI 오류는 502 `AI_SERVICE_ERROR`로 응답. TTS 합성은 이 흐름에 포함하지 않고, 사용자가 답변의 음성 버튼을 누를 때 아래 6번 흐름으로 따로 요청한다. 정상 답변을 저장한 뒤에는 포토카드 획득 판정이 붙는다(379, 아래 8번 흐름. 판정이 실패해도 답변은 그대로 보낸다).
2. 인증: 가입(multipart, 생일·약관 동의 필수) → 로그인 시 Access Token(RS256, 30분)·Refresh Token(14일, Redis 저장) 발급 → Access 만료 시 401 `ACCESS_TOKEN_EXPIRED` → `POST /auth/reissue`로 회전 재발급. 로컬은 JWT 키를 비우면 임시 키를 만들고, 서버는 `JWT_PRIVATE_KEY`·`JWT_PUBLIC_KEY`가 없으면 기동하지 않는다.
3. 구독·결제: 앱이 `GET /plans`로 플랜(FREE·PRO·MAX, 월 요금·일일 한도)을 받음 → `POST /payments/orders`로 주문 생성 → 토스 카드 등록창 → `POST /subscriptions`(새 카드 `authKey` 또는 저장 카드 `cardId`) → 메인 API가 빌링키 발급·첫 결제·구독 시작 → `GET /subscriptions/me`. 빌링키는 AES-256-GCM으로 암호화해 저장(`BILLING_KEY_SECRET`). 자동 갱신 스케줄러·해지·한도 차감은 진행 중(222·225·226).
4. 선제발화 (설계: `backend/docs/proactive-message.md`): "언제"는 배치가 규칙으로, "할지 말지·무슨 말"은 FastAPI가 정한다. 말을 거는 이유(트리거)는 두 가지다: IDLE(마지막 대화 뒤 N~M시간 경과)과 SCHEDULE(사용자가 말한 일정, 321). 배치는 메시지 본문을 읽지 않으며, 일정은 기억 모듈의 일정 API(81)로 받는다.
   - 스캔 잡 ① 일정 스텝(매시간 정각, Tasklet. 321): 선제발화 수신을 켠 활성 회원의 대화방 중 최근 30일 안에 사용자 메시지가 있는 방마다 FastAPI `GET /memory/schedules`(아래 계약)로 오늘~내일의 예정 일정을 조회 → Java 규칙(`ScheduleSendTimeRule`)으로 보낼 시각 계산(일정 당일 09:00, 일정 시각이 09:00 이전이면 전날 20:00, 과거면 지금, 야간 23~08시는 아침, 일정이 이미 시작됐으면 계획 없음) → 보낼 시각이 2시간 안으로 들어온 것만 `trigger_type=SCHEDULE`·`schedule_id`(일정 ID)·`schedule_version`(일정 버전 ID)을 채워 PLANNED 저장. 같은 일정·버전으로는 PLANNED·SENT가 하나뿐이고(DB 부분 고유 인덱스), 같은 대화방에 IDLE 계획이 잡혀 있으면 취소한다(일정 우선). "회원당 24시간 1건"·"연속 무응답 3회"는 적용하지 않는다. 일정 조회가 실패하면 그 회차의 일정 스텝만 멈추고 IDLE 스텝은 돈다.
   - 스캔 잡 ② IDLE 스텝(Spring Batch chunk): `public`에서 대화방별 마지막 메시지 시각·캐릭터의 N~M(`characters.proactive_min_hours`·`max_hours`)·회원 수신 설정(`members.proactive_enabled`)·이전 계획을 SQL로 조회해 대상을 거른다(기준 시각 = 마지막 메시지와 마지막 계획 중 늦은 쪽 + N 경과, PLANNED 없음, 연속 무응답 3회 미만, 회원당 24시간 1건) → Java 규칙(`SendTimeRule`)으로 보낼 시각 계산(랜덤 N~M × 무응답 배수, 과거면 지금, 야간 23~08시는 아침) → `public.proactive_plans`에 PLANNED 저장.
   - 발송(매분 폴링): 시각 지난 PLANNED가 있을 때만 발송 잡(Tasklet) 실행 → 계획마다 Redis `chat:lock:{conversationId}` 획득(못 잡으면 사용자가 대화 중이므로 CANCELED) → 페르소나(그룹 배경 + 캐릭터 프로필 + 닉네임)·최근 이력 40개를 담아 FastAPI `POST /proactive`(아래 계약. `trigger`는 계획에 따라 IDLE 또는 SCHEDULE) → `MESSAGE`면 ASSISTANT 메시지를 `public.messages`에 저장하고 SENT, 출력 차단(`BLOCKED`)이면 SKIPPED(FastAPI는 348부터 `SKIP`으로 답하지 않는다. 이어갈 화제가 없으면 캐릭터 성격에 맞는 일상 안부를 만들고, 일정이 바뀌었거나 취소됐으면 일정 언급 없이, 기억이 처리 중이거나 확인할 수 없으면 이력·기억을 근거로 쓰지 않고 일상 대화를 만든다. 모델이 한 번 다시 시켜도 메시지를 내지 않으면 502 오류로 답해 그 계획은 CANCELED가 된다), 연결 실패·시간 초과면 CANCELED(분 단위 재시도 없음. IDLE은 다음 스캔이 N~M시간 뒤 재계획, SCHEDULE은 같은 일정·버전당 최대 3번까지 다음 스캔이 재계획) → 잠금 해제. 저장된 메시지는 앱 대화 목록에 안 읽은 메시지로 보인다.
   - 푸시(280): SENT가 커밋된 뒤 배치 서버가 FCM으로 회원의 기기 토큰 전부에 알림을 보낸다(제목 = 캐릭터 이름, 본문 = 메시지 앞 100자, data = `conversationId`·`characterId`·`messageId`) → 앱이 알림을 누르면 해당 대화로 이동해 메인 API로 메시지를 조회한다. 커밋 뒤에 보내는 이유: 알림이 저장보다 먼저 도착하거나 롤백된 메시지의 알림이 남지 않게 하기 위해서다. 푸시가 실패해도 SENT는 유지하고(메시지는 앱을 열면 보인다), FCM이 죽었다고 답한 토큰은 지운다.
   - 기기 토큰·알림 설정(280): 앱이 로그인·가입 뒤 FCM에서 받은 기기 토큰을 `POST /api/members/me/push-tokens`로 등록하고 로그아웃 때 `DELETE /api/members/me/push-tokens/{token}`으로 지운다(`public.push_tokens`, 회원당 여러 기기. 탈퇴하면 모두 삭제). 알림 설정은 `GET`·`PATCH /api/members/me/notification-settings`의 두 값이다: `members.proactive_enabled`(끄면 스캔 대상에서 빠져 선제발화 자체를 만들지 않음), `members.push_enabled`(끄면 메시지는 저장하고 푸시만 생략).
5. 관리자 (335. 337~343·357·362 구현, 로컬에서 확인. 서버 배포는 160 예정): 브라우저 → nginx `/admin` 정적 파일(`admin-web` 빌드 결과) → 관리자가 앱과 같은 `POST /api/auth/login`으로 로그인(관리자 전용 로그인 API는 없다. 역할이 `ADMIN`인 계정만 화면에 들어간다) → 관리자 웹이 `/api/admin/**`를 호출 → 메인 API가 토큰의 역할이 `ADMIN`인지 확인하고(아니면 403 `ADMIN_REQUIRED`), 요청마다 DB의 역할·상태를 다시 확인한다(권한 회수·탈퇴·이용 제한이 Access Token 만료 전에도 바로 적용) → `public` 스키마를 읽고 쓴다.
   - 캐릭터 관리(339): `GET /api/admin/characters`·`GET /api/admin/characters/{id}`·`PATCH /api/admin/characters/{id}`. 프로필·첫 인사·페르소나·음성 ID·선제발화 간격 N~M을 고친다. 보낸 값만 바꾸고, 페르소나는 내용이 실제로 바뀔 때만 `persona_version`을 1 올린다. 바뀐 값은 다음 요청부터 쓰인다(앱 조회, 대화 요청의 페르소나, 배치 스캔의 N~M). 삭제·이미지 변경은 없다.
   - 캐릭터·그룹 신규 등록(357): `POST /api/admin/characters`·`GET /api/admin/character-groups`·`POST /api/admin/character-groups`. 캐릭터는 소속 그룹과 코드(영문 소문자·숫자·하이픈, 등록 뒤 변경 불가)를 정해 등록하며, 등록하면 바로 앱 캐릭터 목록에 나오고 대화방을 열 수 있다(숨김 상태 없음). 다른 IP의 캐릭터는 그 IP의 그룹을 먼저 만들어 넣는다: 그룹 배경(`character_groups.context`)이 대화 요청마다 페르소나 앞에 붙으므로 기존 그룹에 넣으면 배경이 섞인다. 코드가 이미 있으면 409 `CODE_ALREADY_EXISTS`. 사진은 등록 요청에 넣지 않고, 등록한 뒤 아래 캐릭터 사진 API로 올린다(앱은 서버의 캐릭터 사진을 쓰므로 앱 작업 없이 보인다. 올리기 전에는 사진 없이 이름 첫 글자).
   - 캐릭터 사진(360): `POST /api/admin/characters/{id}/images`(multipart `image` + `type` `GALLERY`·`BACKGROUND`, 한 장씩 바로 저장)·`PUT /api/admin/characters/{id}/images`(`{ galleryImageIds, backgroundImageId }`). 갤러리는 맨 뒤에 붙고 캐릭터당 최대 10장(설정값, 넘으면 409 `CHARACTER_IMAGE_LIMIT_EXCEEDED`), 배경은 1장이라 다시 올리면 교체한다. 정리는 보낸 순서대로 순서를 다시 매기고 목록에서 빠진 갤러리 사진과 null로 보낸 배경을 지운다. 대표 사진(앱의 아바타·프로필 동그라미)은 갤러리 1순위다. S3 파일은 DB 커밋 뒤에 지우고, 롤백되면 방금 올린 파일만 지운다. 캐릭터 상세 응답에 `galleryImages`·`backgroundImage`가 들어가며 관리자 웹은 수정 화면의 "사진 관리" 서랍에서 다룬다. 바뀐 사진은 앱이 캐릭터 목록·상세를 다시 받을 때(화면 복귀·앱 복귀) 보인다.
   - 회원 관리(340): `GET /api/admin/members`(이메일·닉네임 검색, 상태 필터, 쪽 나누기)·`GET /api/admin/members/{id}`·`PATCH /api/admin/members/{id}/status`(이용 제한 `SUSPENDED` ↔ 해제 `ACTIVE`). 제한의 효과는 기존 장치가 맡는다(로그인 차단, 받아 둔 토큰은 기능마다 403 `MEMBER_SUSPENDED`, 선제발화 스캔·자동 결제 제외). 탈퇴한 회원은 바꿀 수 없고 관리자 계정은 제한할 수 없다(409 `MEMBER_STATUS_NOT_CHANGEABLE`). 제한 사유·제한한 관리자는 저장하지 않는다.
   - 대화 조회(341, 읽기 전용): `GET /api/admin/members/{id}/conversations`(회원의 대화방: 캐릭터·메시지 수·마지막 대화 시각)·`GET /api/admin/conversations/{id}/messages`(최신 메시지가 먼저, 쪽 나누기). 앱과 달리 차단된 메시지도 본문과 함께 보여 주고, 선제발화로 보낸 메시지를 표시한다. 장기기억(`ai` 스키마)은 읽지 않는다.
   - 구독·결제 현황(342, 읽기 전용): `GET /api/admin/subscriptions`(자동 갱신 계약 기준. 기본은 이용 중인 계약, 상태로 끝난 계약도 조회)·`GET /api/admin/payments`(결제 전·승인·실패·취소 모두, 실패 이유 포함). 빌링키·PG 거래 키·카드 정보는 응답에 넣지 않는다. 환불·해지·플랜 변경은 없다.
   - 대시보드(343): `GET /api/admin/dashboard`. 회원(전체·오늘 가입·이용 제한·탈퇴), 구독·매출(플랜별 이용 회원 수, 이번 달 승인된 결제 금액), 오늘 대화(회원 메시지·캐릭터 답변·차단·대화한 회원 수), 캐릭터별(대화방 수·최근 7일 메시지 수), 선제발화(최근 7일 보냄·답장 받음·건너뜀·취소), 음성(오늘 듣기 횟수)을 화면을 열 때 `public` 테이블에서 SQL로 바로 센다. "오늘"·"이번 달"·"최근 7일"은 한국 시간 기준이다. 통계 테이블·집계 배치는 두지 않는다(베타 규모에서는 충분히 빠르다. 날짜별 추이가 필요해지거나 메시지가 많아져 느려지면 그때 배치 집계를 검토). 화면에서는 캐릭터별 이용을 가로 막대 그래프로 보여 준다.
   - 선제발화 계획·발송 내역(362, 읽기 전용): `GET /api/admin/proactive-plans`. 상태로 골라 본다(기본은 보낼 예정 `PLANNED`, 보낼 시각 빠른 순. `SENT`·`SKIPPED`·`CANCELED`는 최근 순). 계획마다 회원·캐릭터·이유(IDLE·SCHEDULE)를 붙여 주고, 보낸 건은 실제 보낸 시각(저장된 메시지의 시각)·메시지 앞 100자·답장 여부를 준다. 건너뜀·취소의 이유는 `proactive_plans`에 저장하지 않아 보여 주지 못한다. 일정 기반 계획은 보낼 시각 2시간 전에 생기므로 그보다 먼 예정은 목록에 없다. 계획 취소·즉시 발송은 없다.
   - 포토카드 관리(381, 로컬에서 확인): `GET /api/admin/characters/{id}/photocards`(포토카드 목록과 등급 확률. 카드마다 얻은 회원 수, 등급마다 카드 수)·`POST /api/admin/characters/{id}/photocards`(multipart `image` + `gradeCode`, 한 장씩 바로 등록)·`PUT /api/admin/characters/{id}/photocard-rates`(`{ rates: [{ gradeCode, ratePercent }] }`)·`PATCH /api/admin/photocards/{id}`(등급 변경)·`DELETE /api/admin/photocards/{id}`. 등급 확률은 캐릭터마다 따로 정하며, 모든 등급을 한 번씩·각각 0~100(소수 둘째 자리까지)·합이 정확히 100이 아니면 400으로 거절한다. 한 명이라도 얻은 카드는 지울 수 없다(409 `PHOTOCARD_ALREADY_OWNED`, 회원 사진첩에서 사라지지 않게). 등록·등급 변경·확률은 바로 반영돼 다음 뽑기부터 쓰인다. 이미지는 비공개 S3 `photocards/{캐릭터ID}/`에 올리고 DB에는 키만 저장하며, 등록이 롤백되면 방금 올린 파일을, 삭제는 DB 커밋 뒤에 파일을 지운다. 관리자 웹은 캐릭터 수정 화면의 "포토카드" 서랍에서 다룬다.
   - 관리자 계정: 가입한 계정의 `members.role`을 DB에서 `ADMIN`으로 직접 바꿔 만든다(지정 화면 없음. 2026-11-11 유지 결정).
   - 규칙 상세는 `backend/README.md`의 "관리자 API", 화면 구조는 `admin-web/README.md`에 있다.
6. 음성(TTS) (314·315, 예정. Notion API 명세서 `voice | 음성` VOICE-1~3): 앱이 캐릭터 답변의 음성 버튼 → `POST /api/chats/{characterId}/messages/{messageId}/voice` → 메인 API가 본인 대화의 ASSISTANT 메시지인지·Pro·Max 플랜인지 확인 → 이미 만든 음성이면 한도 차감 없이 그대로 사용 → 처음이면 `TTS_DAILY` 한도 차감(PRO 80·MAX 240, FREE는 없음. 요청 키 `tts:{messageId}`, 실패 시 환불) → `public.message_voices`에 상태 기록 → FastAPI `POST /tts`(메시지 ID·캐릭터 ID·본문·`voiceId`)를 비동기 호출 → FastAPI가 TTS 합성 후 WAV를 비공개 S3 `chat-audio/{characterId}/{messageId}.wav`에 저장하고 키 반환 → 메인 API가 키를 메시지 음성에 연결. 앱은 `GET .../voice`로 상태를 확인하고 `GET .../voice/audio`로 메인 API가 S3에서 읽어 주는 `audio/wav`를 재생한다. 한 메시지는 한 번만 합성하고 다시 듣기는 저장된 파일을 쓴다.
   - 음성 삭제(184, 예정): 메인 API는 답변·대화 삭제 또는 회원 탈퇴가 DB에 반영된 뒤, 삭제 대상의 객체 키를 사용해 비공개 S3에서 관련 WAV를 직접 삭제한다. S3 삭제에 실패하면 같은 객체 키로 재시도할 수 있도록 실패를 기록한다. [184번 설계 합의](https://ssafy.atlassian.net/browse/S15P31C109-184?focusedCommentId=315242)
7. 비공개 이미지 조회 (207): 앱이 받은 이미지 주소(`STORAGE_BASE_URL` + 키 = `GET /api/images/{키}`)를 토큰과 함께 부름 → 메인 API가 키 형식 확인 → 키 앞부분에 맞는 `ImageAccessPolicy`로 볼 권한 확인(`members/`는 본인의 현재 프로필·배경만, `characters/{id}/gallery/`·`characters/{id}/background/`는 로그인한 이용 가능 회원 누구나 단 지금 `character_images`에 있는 키만, 359) → S3에서 읽어 원래 Content-Type으로 전달(`Cache-Control: private, max-age=31536000, immutable`). 규칙 없음·권한 없음·파일 없음은 모두 404.
   - 캐릭터 사진(359): `public.character_images`에 갤러리(`GALLERY`, 순서 있음)와 배경(`BACKGROUND`, 캐릭터당 1장)으로 키를 저장한다. 앱의 캐릭터 목록·상세 응답에 `galleryImages`(상세 화면 갤러리)·`backgroundImageUrl`(프로필 화면 배경, 없으면 앱 기본 배경)·`profileImageUrl`(= 갤러리 1순위, 앱 전체 아바타)을 넣는다. 목록에도 넣는 이유는 앱이 목록 데이터로 프로필·상세 화면을 먼저 그리기 때문이다. `characters.profile_image_url` 칸은 쓰지 않는다.
8. 포토카드·사용자 사진첩 (에픽 378. 획득 판정 379·사진첩 조회 380·관리자 관리 381은 구현해 로컬에서 확인, 앱 화면은 382·399에서 만든다): 회원이 한 캐릭터와 대화한 횟수가 50의 배수가 될 때마다 메인 API가 그 캐릭터의 포토카드 1장을 지급한다. 횟수는 정상 답변을 받은 메시지만 1회로 센다(차단·시간 초과·오류는 세지 않고 재시도도 두 번 세지 않는다. 하루 대화 한도와 같은 기준). 메시지를 매번 세지 않고 회원·캐릭터별 횟수를 `public.photocard_progress`에 따로 두며, 이 표를 만든 뒤의 대화부터 센다. 50번째에 줄 카드가 없으면 그 차례는 지나간다. 뽑기는 2단계다(`PhotocardDrawRule`): ① 그 캐릭터의 등급 확률로 등급(전설·희귀·일반)을 정한다 → ② 그 등급의 카드 중 회원이 아직 갖지 않은 카드에서 하나를 균등 랜덤으로 고른다. 이미 얻은 카드는 다시 지급하지 않는다(DB 고유 제약). 뽑힌 등급의 카드를 다 모았으면 아래 등급 → 위 등급 순으로 남은 카드를 찾고, 그 캐릭터의 카드를 전부 모았으면 지급하지 않는다. 등급 확률을 설정하지 않은 캐릭터는 지급하지 않고, 확률이 0%인 등급은 꺼 둔 것으로 보아 대신 주지도 않는다. 얻은 카드는 사진첩 조회 API `GET /api/photocards/me`로 받는다(380. 최근에 얻은 순서의 배열, `?characterId=`로 한 캐릭터만. 한 장은 `{ id, characterId, gradeCode, gradeName, imageUrl, acquiredAt }`). 이미지는 7번 흐름의 `GET /api/images/{키}`로 받는다(`PhotocardImageAccessPolicy`: `photocards/` 경로는 그 카드를 얻은 회원만, 관리자는 등록된 카드 모두 381. 그 밖에는 404). 메시지 전송 응답에 `acquiredPhotocard`(이번 답변으로 얻은 카드, 없으면 null. 저장된 답을 돌려주는 재시도에는 담지 않는다)가 들어가고, 앱은 이것으로 획득 알림을 띄운다(382). 포토카드 등록·등급·확률은 관리자가 정한다(381, 위 5번 흐름). 등급·캐릭터는 코드에 고정하지 않고 DB에서 관리한다.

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

### 배치 서버 ↔ FastAPI 선제발화 계약 (S15P31C109-279·321, FastAPI 구현 305. 2026-11-10 로컬에서 배치와 연동 확인. 상세는 Notion API 명세서 `chat | AI 대화` → `/proactive`)

```
POST /proactive
요청: { userId, characterId,
        history: [ … ] (≤40개, /chat과 같음. 이전 선제발화도 assistant로 포함),
        persona: { name, profile(그룹 배경 + 캐릭터 프로필 + [대화 상대] 닉네임 단락), version },
        trigger: { type: "IDLE", idleHours }                        ← /chat과 달리 현재 사용자 메시지가 없다
              또는 { type: "SCHEDULE", eventId, versionId } }      ← 일정 기반(321). 일정 API의 event_id·version_id
응답 200: { result: "MESSAGE", message: { text, emotion } }
      또는 { result: "BLOCKED", blocked: { stage: "OUTPUT", code, message } }   ← /chat과 같은 형식
오류: /chat과 같은 { code, message } (422·502·503·504)   ← 모델이 재시도 뒤에도 메시지를 내지 않으면 502 PERSONA_UPSTREAM_ERROR (348. `SKIP` 응답은 없어졌다)
```

배치도 연결 3초·읽기 30초로 기다리고(`peachtalk.ai.*`, api와 같은 이름), `AI_CLIENT=fake`면 가짜 선제발화를 만든다. 호출 중에는 대화방 잠금을 쥐고 있어 사용자 메시지는 409로 거절된다. 기억 담당과 합의한 것(81): 선제발화에는 장기기억 중 예정 일정만 쓰고, 생성된 선제발화는 기억 추출 대상에 넣지 않는다.

### 배치 서버 ↔ FastAPI 일정 조회 계약 (S15P31C109-81·321, snake_case. 상세는 `ai-service/docs/memory-context-contract.md` 12절)

```
GET /memory/schedules?user_id=&character_id=&from=&to=        ← from·to는 날짜(YYYY-MM-DD), 양 끝 포함
응답 200: { user_id, character_id, from_date, to_date,
           facts: [ { event_id, version_id, event_date, event_time("HH:MM" 또는 null), content, … } ] }   ← 예정 일정만, 최대 100건
오류: { code, message } — 422 VALIDATION_ERROR, 503 DB_UNAVAILABLE
```

배치는 `event_id`·`version_id`·날짜·시각만 쓰고 일정 내용은 읽지 않는다. 일정 조회 연결부는 `SCHEDULE_CLIENT`(없으면 `AI_CLIENT`를 따름)로 `fake`/`fastapi`를 고르며, `fake`의 기본은 일정 없음이다.

## 설계 규칙

- 모든 기능은 외부 IP 캐릭터를 추가할 수 있도록 확장 가능하게 만든다. 캐릭터 정보(이름·이미지·페르소나·음성 설정)는 코드에 하드코딩하지 않고 DB에서 관리하며, 관리자 웹에서 등록·수정한다. (CLAUDE.md 규칙)
- 모델 호출은 FastAPI 안에서 별도 연결부로 분리해 LLM·TTS 제공업체를 설정으로 바꿀 수 있게 한다. 결제·이미지 저장소·AI 호출도 메인 API에서 같은 방식(`fake`/실제 구현체를 설정으로 선택)이다.
- 메인 API와 FastAPI가 같은 DB를 쓰지만 스키마로 소유를 나눈다. `public`은 메인 API·배치 서버만 읽고 쓰며(테이블 생성은 메인 API의 Flyway만), FastAPI는 `ai` 스키마만 읽고 쓴다. Spring Batch 실행 기록은 배치 서버만 쓰는 `batch` 스키마에 둔다. FastAPI가 필요한 `public` 데이터(페르소나·대화 이력 등)는 메인 API 또는 배치 서버가 요청에 담아 전달한다. 반대로 배치 서버가 필요한 `ai` 데이터(예정 일정)는 `ai` 스키마를 직접 읽지 않고 FastAPI의 API로 받는다. 결합도를 낮추고 책임을 분리하기 위한 규칙이다.
- 검증 책임 분리: 서비스 이용 정책 검증(사용자 플랜 권한, 메시지 길이 등)은 메인 API가, AI 입력·출력 안전성 검증(부적절한 AI 요청, 프롬프트 공격, 부적절한 응답)은 FastAPI가 맡는다. 차단 여부는 FastAPI가 판단하고, 메인 API는 그 결과를 받아 메시지 상태를 변경한다.
- S3 버킷은 비공개다. 앱은 S3 주소를 직접 받지 않고 메인 API 조회 API로 받는다. 새 비공개 이미지 종류는 Spring에 그 경로의 S3 권한을 받고 `ImageAccessPolicy` 구현체를 추가하고 DB에 키를 저장하면 같은 `/api/images`로 중계된다. 파일 키는 내용이 바뀔 때마다 새로 만든다(같은 키 = 같은 내용).
- 관리자 API는 `/api/admin/` 아래에만 둔다. 이 경로로 시작하는 API는 자동으로 관리자 전용이 된다(329: 토큰 역할 확인 + 요청마다 DB 확인). 관리자 웹은 DB에 직접 접근하지 않고 관리자 API만 부른다. 관리자 API 코드는 메인 API의 `admin` 패키지에 모으고, 다른 기능(회원·구독·채팅)의 저장소는 고치지 않고 조회 전용 저장소와 관리자용 응답을 따로 둔다(비밀번호·빌링키 같은 값은 응답에 담지 않는 것이 기본).
- 앱 ↔ 메인 API, 메인 API ↔ FastAPI의 JSON 필드는 모두 camelCase다(배치 서버 ↔ FastAPI `/proactive`도 같다). 예외로 기억 모듈의 API(`/memory/*`)는 snake_case다. 오류 본문은 `{ code, message }`로 통일한다.

### 테이블별 읽기·쓰기 주체

| 데이터 | 쓰기(등록·수정) | 읽기 |
| --- | --- | --- |
| 캐릭터·그룹·페르소나·음성 ID(`characters.voice_id`) | 메인 API(관리자 API로 수정 339, 캐릭터·그룹 신규 등록 357. 처음 데이터는 Flyway 시드) | 메인 API (FastAPI에는 요청으로 전달) |
| 회원·약관 동의·플랜·구독·결제·빌링키 | 메인 API(회원 이용 제한·해제는 관리자 API 340. 구독·결제는 관리자가 바꾸지 않는다) | 메인 API(관리자 조회 340·342, 대시보드 집계 343. 비밀번호·빌링키·카드 정보는 내보내지 않는다) |
| Refresh Token (Redis) | 메인 API | 메인 API |
| 대화 메시지 | 메인 API(사용자 메시지·AI 답변·감정·차단 상태), 배치 서버(선제발화 ASSISTANT 메시지) | 메인 API(관리자 조회 341·대시보드 집계 343은 차단 메시지도 본다), 배치 서버(최근 이력. FastAPI에는 요청으로 전달) |
| 메시지 음성(`public.message_voices`, 예정) | 메인 API(요청·상태·S3 키 연결) | 메인 API |
| 음성 WAV 파일(S3 `chat-audio/`, 예정) | FastAPI(저장) | 메인 API(앱에 스트리밍) |
| 회원 이미지 파일(S3 `members/`) | 메인 API | 메인 API(앱에 전달) |
| 캐릭터 사진(`public.character_images`, S3 `characters/`) | 메인 API(관리자 API로 올리기·순서 변경·삭제 360) | 메인 API(앱 캐릭터 목록·상세 응답과 이미지 조회 359, 관리자 캐릭터 상세) |
| 포토카드(`public.photocards`)·등급(`photocard_grades`)·캐릭터별 등급 확률(`photocard_grade_rates`)·회원이 얻은 카드(`member_photocards`)·대화 횟수(`photocard_progress`), S3 `photocards/` (379~381) | 메인 API(포토카드 등록·등급·확률은 관리자 API 381, 획득 기록은 채팅 처리 중 379) | 메인 API(사진첩 조회·이미지 조회 380, 관리자 포토카드 목록 381) |
| 장기기억·임베딩·기억 작업 큐(`ai` 스키마, pgvector) | FastAPI(작업 등록), 기억 워커(추출·저장) | FastAPI(답변 전 조회, 선제발화용 일정 조회·직전 확인), 기억 워커. 배치 서버는 직접 읽지 않고 FastAPI 일정 API로 예정 일정만 받는다 |
| 선제발화 계획(`public.proactive_plans`), 캐릭터 간격 N~M 컬럼 | 배치 서버(계획 생성·상태 변경), 메인 API(N~M은 관리자 API 339) | 배치 서버, 메인 API(관리자 대화 조회의 선제발화 표시 341, 대시보드 집계 343, 계획·발송 내역 조회 362) |
| 푸시 기기 토큰(`public.push_tokens`), 회원 알림 설정(`members.proactive_enabled`·`push_enabled`) | 메인 API(앱이 토큰 등록·삭제, 설정 변경), 배치 서버(FCM이 죽었다고 답한 토큰 삭제) | 메인 API, 배치 서버(스캔 대상·푸시 대상 확인) |
| Spring Batch 실행 기록(`batch` 스키마) | 배치 서버 | 배치 서버 |

## 아직 그림에 없거나 미확정인 것

- 전체 구성 그림(`architecture_latest.png`)은 v3 그대로다. Redis 컨테이너(메인 API·배치 공용), 기억 워커 컨테이너(ai-worker → ai 스키마·GMS), 배치 서버의 실제 연결(public·batch 스키마, Redis 잠금, FastAPI `/proactive`·`/memory/schedules`, FCM 푸시와 앱의 기기 토큰 등록), 메인 API↔비공개 S3(이미지·음성 조회 중계, 앱은 S3 직접 접근 없음), 메인 API→FastAPI `/tts`→S3 WAV, 결제 API→토스페이먼츠, Jenkins 배포 단계 미구현을 반영해 다시 그려야 한다.
- nginx·도메인·HTTPS: 서버용 Compose(`infra/deploy/`)에 nginx 서비스와 외부 포트가 없고 인프라 스토리에도 없다. 이게 없으면 EC2에 서비스를 올려도 앱이 접속할 수 없다.
- 선제발화 잔여: 배치 ↔ FastAPI `/proactive` 연동은 로컬에서 MESSAGE·SKIP만 확인했다(BLOCKED 응답·SCHEDULE 트리거·서버 연동은 확인 전. SKIP을 없앤 348이 서버 AI 컨테이너에 반영됐는지도 확인 전), 배치 서버 Dockerfile·서버 compose(Redis 의존·FCM 서비스 계정 키 전달 포함, 인프라와 함께. 인수 자료는 `backend/docs/batch-server-handoff.md`). `/proactive` 응답에 `usage`를 넣을지는 AI 담당 결정.
- 장기기억 운영: 기억 작업 등록 실패 시 채팅 처리 정책(235, 지금은 채팅 전체가 502).
- 금칙어 검사가 서비스 이용 정책(메인 API)과 AI 안전성 검사(FastAPI) 중 어느 쪽인지. 지금은 양쪽 모두 사전식 금칙어 검사가 없고 FastAPI의 LLM 판정만 있다.
- TTS 잔여: 아야의 `voice_id` 미정(니아 `niah-b`, 코미 `komi-a`). 메인 API↔FastAPI `POST /tts` 계약은 AI 담당(김신정) 합의 대기, FastAPI 구현(AI 티켓 미생성). 그때까지 메인 API는 가짜 TTS 연결부로 개발.
- 비공개 S3 전환 순서: 207 배포 → 서버 `STORAGE_BASE_URL`을 `https://{서버 주소}/api/images`로 변경 → 버킷 비공개 전환(175). 앱은 이미지 주소에 토큰을 붙여 불러야 한다(FE 후속 티켓).
- 관리자 페이지(335): 관리자 웹과 관리자 API(337~343, 캐릭터·그룹 신규 등록 357, 선제발화 계획·발송 내역 조회 362, 캐릭터 사진 360)는 구현해 로컬에서 확인했다. 남은 것은 서버 배포다: nginx `/admin` 연결(160)과 360·362까지 들어간 메인 API·관리자 웹 재배포, 서버 DB에서 첫 관리자 계정 지정. 서버에서의 동작은 아직 확인하지 못했다. 만들지 않은 것: 캐릭터 숨김·삭제, 캐릭터 그룹 수정·삭제, 선제발화 건너뜀·취소 이유 기록과 계획 수동 취소·즉시 발송, 날짜별 추이 차트, 관리자 지정 화면, 이용 제한 사유·캐릭터 수정 이력 기록, 환불·강제 해지.
- 포토카드(378): 메인 API와 관리자 웹(379~381)은 구현해 로컬에서 확인했다. 남은 것: 서버 배포와 서버 Spring의 S3 `photocards/*` 권한(올리기·읽기·지우기. 없으면 서버에서 카드 등록이 실패한다), 배포 뒤 관리자가 캐릭터마다 확률을 저장하고 카드를 올리기(그 전에는 횟수만 쌓이고 지급되지 않는다), 앱의 사진첩 화면과 획득 알림(382·399). 정하지 않은 것: 얻지 못한 카드의 수·실루엣과 다음 카드까지 남은 횟수를 앱에 줄지. 만들지 않은 것: 등급 추가·이름 변경 화면(DB에서 직접), 카드 이미지 교체(지우고 다시 올린다).
- 신고: 신고 테이블과 앱의 신고 기능이 없다. 신고 저장을 누가 만들지 담당과 합의가 필요하고, 관리자 신고 화면은 그 뒤에 만든다(335 범위 밖).
- 앱 배포 경로(APK 빌드·내부 배포)는 그림에 없다.

## 변경 이력

| 버전 | 일자 | 내용 |
| --- | --- | --- |
| v1 | 2026-10-19 | 최초 초안. 앱 확정 이후 구성: nginx · Spring Boot ×2 · FastAPI · PostgreSQL+pgvector, 외부 LLM/TTS/S3/FCM/결제 API, Jenkins 배포 |
| v2 | 2026-10-20 | 캐릭터 페르소나는 FastAPI가 DB에서 직접 조회(메인 API는 ID와 입력값만 전달). 테이블별 읽기·쓰기 주체 표 추가. 그림은 v1 그대로(FastAPI→DB 화살표 라벨에 "페르소나 조회" 추가 필요) |
| v3 | 2026-10-21 | v2를 뒤집어 FastAPI는 `public`을 읽지 않고 `ai` 스키마만 사용. 페르소나·대화 이력은 메인 API가 요청에 담아 전달. 검증 책임 분리(이용 정책은 메인 API, AI 안전성·차단 판단은 FastAPI, 상태 변경은 메인 API). AI 답변 저장은 메인 API. 기억 추출·저장은 응답 후 비동기. LLM 호출은 SSAFY GMS 경유. 채팅 흐름에서 TTS 제외. 채팅 흐름 그림 `chat-flow_latest.png` 추가. 전체 구성 그림도 v3로 다시 그림(DB를 public·ai 스키마로 분리, 메인 API→FastAPI 요청 내용 표기, SSAFY GMS·AI 모델 표기, TTS·S3는 후속으로 점선) |
| v4 | 2026-11-02 | 구현 기준으로 정리. 메인 API↔FastAPI `/chat` 계약(118) 확정·실연동 성공. 차단·실패를 HTTP 오류 코드로 앱에 전달. 결제 수단은 토스페이먼츠 빌링키 자동결제(인앱결제 아님). Redis 컨테이너(Refresh Token) 추가. S3는 메인 API(회원 이미지)도 사용. LLM·가드레일·임베딩 모델 표기. 인증·구독 흐름 추가. 미구현(nginx·한도·잠금·배치·관리자·TTS)을 "미확정" 목록에 명시. 그림은 v3 그대로 |
| v5 | 2026-11-05 | 기억 워커를 별도 컨테이너 `ai-worker`(같은 AI 이미지, `python -m app.memory.jobs`)로 확정·EC2 적용(236). 컨테이너 6→7개. 근거: 같은 프로세스는 기억 저장마다 요청 처리를 2.5~4.4초 막음(`ai-service/eval/results/worker-run-mode-2026-11-05.md`). 읽기·쓰기 주체 표에 워커 추가. 그림은 v3 그대로 |
| v6 | 2026-11-09 | 배치 서버 구현 반영(277~279): Spring Batch 스캔 잡(매시간, 마지막 대화 시각 기준 N~M 랜덤·야간·무응답 배수. 일정·기억은 첫 버전에서 제외) → `public.proactive_plans` → 발송 잡(매분 폴링, Redis `chat:lock` 공유, FastAPI `POST /proactive`, ASSISTANT 메시지 직접 저장). 선제발화 저장 경로 확정(배치가 DB에 직접). `batch` 스키마(Spring Batch 메타) 추가. 배치↔FastAPI `/proactive` 계약 추가(AI 합의 대기). 채팅 흐름에 한도(222)·잠금 409 두 종류(215·279)·재시도(216) 반영. 미확정 목록에서 215·216·222·85·저장 경로 제거, 선제발화 잔여 추가. 그림은 v3 그대로 |
| v7 | 2026-11-09 | S3를 비공개 버킷으로 전환하고 앱은 메인 API 이미지 조회 API `GET /api/images/{키}`로 받음(207 구현, `ImageAccessPolicy`로 경로별 권한). TTS 흐름 확정(314·315 예정): 앱 → 메인 API(Pro·Max 권한, `TTS_DAILY` PRO 80·MAX 240, 재조회는 미차감) → FastAPI `POST /tts` → WAV를 S3 `chat-audio/`에 저장·키 반환 → 메인 API가 `audio/wav` 스트리밍. mp3 → WAV. `characters.voice_id`·`message_voices` 추가. 미확정에 TTS 잔여·S3 전환 순서 추가. 그림은 v3 그대로 |
| v8 | 2026-11-10 | FCM 푸시 구현 반영(280): 배치 서버가 Firebase Admin SDK로 직접 발송(커밋 뒤, `PUSH_CLIENT`), `public.push_tokens`·`members.push_enabled`, 기기 토큰·알림 설정 API, 앱의 토큰 등록·알림 탭 이동. 일정 기반 선제발화 반영(321): 스캔 잡에 일정 스텝 추가(배치 → FastAPI `GET /memory/schedules`, 당일 09:00·이른 일정은 전날 20:00, 일정 우선·같은 일정·버전 1회), `/proactive` `trigger`에 SCHEDULE 추가, 일정 조회 계약 추가. 미확정에서 FCM·기기 토큰·수신 설정 화면·선제발화의 장기기억 사용 여부 제거. 그림은 v3 그대로 |
| v9 | 2026-11-10 | FastAPI `POST /proactive` 구현 반영(305, IDLE·SCHEDULE 트리거). 배치 발송 잡을 실제 FastAPI에 붙여 로컬 연동 확인(MESSAGE → 메시지 저장·SENT, SKIP → SKIPPED. BLOCKED·SCHEDULE 트리거·서버 연동은 확인 전). 미확정에서 `/proactive` 구현·알림 작은 아이콘(323) 제거, 배치 서버 인수 자료(330) 위치 추가. 그림은 v3 그대로 |
| v10 | 2026-11-10 | 관리자 페이지 구성 확정(335, 336): 관리자 웹은 저장소 최상위 `admin-web/`(Vite + React + TypeScript + Ant Design), 빌드 결과를 nginx가 `/admin`으로 서빙. 관리자 API는 `/api/admin/**`만 쓰고 권한 확인 구현(329) 반영, 나머지 API는 예정(337~343). 관리자 흐름을 로그인·권한 확인·화면 5종으로 구체화. 대시보드는 화면을 열 때 SQL로 바로 집계(통계 테이블·집계 배치 없음). 관리자 계정은 DB에서 직접 지정. 신고 관리는 이번 범위 밖(신고 저장 담당 합의 필요). 그림은 v3 그대로 |
| v11 | 2026-11-11 | 관리자 페이지 구현 반영(337~343, 로컬 확인): 관리자 웹 `admin-web/`(로그인·공통 메뉴·화면 5종), 관리자 API(캐릭터 조회·수정, 회원 조회·이용 제한, 대화 조회, 구독·결제 현황, 대시보드 집계)를 "예정"에서 "구현"으로 바꾸고 API와 화면별 규칙을 주요 흐름 5에 추가. 설계 규칙에 관리자 API의 `admin` 패키지·조회 전용 저장소 분리 추가. 읽기·쓰기 주체 표에 관리자 API의 수정·조회 반영. 결정: 관리자 화면에 IP 제한을 두지 않음, 관리자 계정은 DB에서 직접 지정 유지. 미확정의 관리자 항목을 서버 배포(160)와 만들지 않은 것으로 정리. 그림은 v3 그대로 |
| v12 | 2026-11-11 | 관리자 캐릭터·그룹 신규 등록 반영(357, 로컬 확인): `POST /api/admin/characters`, `GET`·`POST /api/admin/character-groups` 추가. 등록하면 바로 앱에 노출(숨김 상태 없음), 다른 IP는 그룹을 따로 만든다. 읽기·쓰기 주체 표에서 신규 캐릭터 추가를 Flyway 시드에서 관리자 API로 변경. 미확정의 "만들지 않은 것"에서 캐릭터 신규 등록을 빼고 캐릭터 숨김·삭제·이미지 등록, 그룹 수정·삭제를 추가. 그림은 v3 그대로 |
| v13 | 2026-11-11 | 관리자 선제발화 계획·발송 내역 조회 반영(362, 로컬 확인): `GET /api/admin/proactive-plans`와 관리자 웹 "선제발화" 화면(예정·보냄·건너뜀·취소) 추가. 읽기·쓰기 주체 표의 선제발화 계획 읽기에 관리자 조회 추가. 미확정에서 관리자용 계획 조회 화면을 빼고, 만들지 않은 것에 건너뜀·취소 이유 기록과 계획 수동 취소·즉시 발송을 추가. `/proactive`가 SKIP으로 답하지 않게 된 것 반영(348, AI 담당 변경): 응답은 MESSAGE·BLOCKED뿐이고, 화제·일정·기억이 없어도 일상 대화를 만들며, 끝내 메시지가 없으면 502(계획은 CANCELED). 그림은 v3 그대로 |
| v14 | 2026-11-12 | 캐릭터 사진 반영(359 조회·360 관리자, 로컬 확인): `public.character_images`(갤러리·배경)와 S3 `characters/` 경로 추가, 이미지 조회 권한 규칙에 캐릭터 사진 추가. 앱 캐릭터 목록·상세에 `galleryImages`·`backgroundImageUrl`·`profileImageUrl`(= 갤러리 1순위). 관리자 API `POST`·`PUT /api/admin/characters/{id}/images`(한 장씩 올리기, 순서·삭제 정리). 캐릭터 등록의 "프로필 이미지는 앱 안에 둔다"를 서버 사진 사용으로 변경, 미확정의 "프로필 이미지 등록" 제거. 그림은 v3 그대로 |
| v15 | 2026-11-12 | 포토카드·사용자 사진첩 계획 반영(에픽 378, 379~382 예정): 주요 흐름 8 추가(대화 50회마다 1장, 등급 확률 → 등급 안 미보유 카드 균등 랜덤, 중복 없음, 등급 소진 시 아래 → 위 등급, 확률 미설정 캐릭터는 미지급). 채팅 흐름에 획득 판정, 관리자 흐름에 포토카드 관리 추가. S3 `photocards/` 경로와 읽기·쓰기 주체 표에 포토카드 추가. 미확정에 테이블·API 주소·획득 응답 형식 추가. 그림은 v3 그대로 |
| v16 | 2026-11-13 | 포토카드 획득 판정 구현 반영(379, 로컬 테스트 확인): 테이블 5개 확정(`photocard_grades`·`photocards`·`photocard_grade_rates`·`member_photocards`·`photocard_progress`, V22). 횟수 기준을 "사용자가 보낸 메시지"에서 "정상 답변을 받은 메시지"로 변경(하루 대화 한도와 같은 기준, 표를 만든 뒤부터 셈), 횟수는 별도 표에 둠. 확률 0% 등급은 쓰지 않음, 줄 카드가 없는 차례는 지나감. 미확정에서 테이블 이름 제거. 그림은 v3 그대로 |
| v17 | 2026-11-16 | 포토카드 사진첩 조회·관리자 관리 구현 반영(380·381, 로컬 확인): 사진첩 조회 `GET /api/photocards/me`, 메시지 전송 응답의 `acquiredPhotocard`, `PhotocardImageAccessPolicy`(얻은 회원만, 관리자는 등록된 카드 모두). 관리자 API 5개(목록·등록·등급 확률 저장·등급 변경·삭제)와 관리자 웹 "포토카드" 서랍, 확률은 합 100이 아니면 거절, 얻은 회원이 있는 카드는 삭제 불가. 미확정의 포토카드 항목을 서버 배포·S3 권한·앱 화면으로 정리. 그림은 v3 그대로 |

구버전은 `archive/`에 md·png 한 쌍으로 보관한다. 새 버전을 만들 때는 현재 `architecture_latest.*`를 `archive/architecture_vN.*`로 옮긴 뒤 교체한다. 채팅 흐름 그림이 바뀌면 `chat-flow_latest.png`를 `archive/chat-flow_vN.png`로 같은 방식으로 보관한다.
