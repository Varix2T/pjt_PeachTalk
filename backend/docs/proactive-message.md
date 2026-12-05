# 선제발화 설계 (S15P31C109-18 에픽, 스토리 277~280·321. 2026-11-04 초안)

캐릭터가 먼저 말을 거는 기능. 배치 서버(Spring Batch)가 "언제"를 정하고, FastAPI가 "할지 말지·무슨 말"을 정한다.
전체 구성은 `docs/architecture/architecture_latest.md` 흐름 4, 채팅 흐름은 `docs/architecture/chat-flow_latest.png` 참고.

## 1. 결정 요약

| 항목 | 결정 | 이유 |
| --- | --- | --- |
| 트리거 | IDLE: 마지막 대화 뒤 N~M시간 경과 (랜덤). SCHEDULE(321): 사용자가 말한 일정 당일 아침 (11절) | 배치는 메시지 본문을 해석하지 않는다. 일정("내일 면접")은 기억 모듈의 일정 API(81)로 받는다 |
| 내용 결정 | FastAPI가 기억·최근 대화를 보고 `MESSAGE` 또는 `SKIP` | "정말 할 말 있을 때만" 판단은 LLM만 할 수 있다 |
| 발송 방식 | 폴링. `@Scheduled` 1분마다 "시각 된 계획 있나" 조회, 있을 때만 발송 잡 실행 | 타이머 등록은 재시작 시 소실, Quartz는 과함. 빈 잡 실행 기록이 쌓이지 않게 조회를 잡 밖에 둔다 |
| 동시성 | 215의 Redis 잠금 `chat:lock:{conversationId}`를 배치도 같은 키로 잡는다 | 생성 중(≤30초) 사용자 메시지와 뒤섞이지 않게. 못 잡으면 계획 취소 |
| Spring Batch | 쓴다. 메타 테이블은 `batch` 스키마에 자동 생성 | 스캔·발송을 잡 단위로 기록·재실행하기 위해서다. 메타는 public·ai와 분리. (처음에는 통계 집계도 이 서버에서 돌릴 계획이었으나, 관리자 대시보드는 요청 때 SQL로 바로 세기로 했다. S15P31C109-343) |
| 요청 조립 | `/chat`과 같이 페르소나·닉네임·최근 이력을 배치가 public에서 꺼내 담는다 | FastAPI는 public을 읽지 않는다는 규칙 |

## 2. 흐름

```
스케줄러 (배치 서버 안의 @Scheduled 메서드 2개)
 ├─ 매시간 → 스캔 잡 (일정 스텝 → IDLE 스텝) ────────▶ 계획 테이블 INSERT
 └─ 매 1분 → 시각 된 PLANNED 있나? (LIMIT 1) ─있으면─▶ 발송 잡
                                                        ├ 1. 계획 목록 조회
                                                        ├ 2. 계획마다 Redis 잠금 시도 → 실패면 CANCELED
                                                        ├ 3. 페르소나·닉네임·최근 이력 조회
                                                        ├ 4. FastAPI 선제발화 요청
                                                        ├ 5. MESSAGE → messages에 ASSISTANT INSERT, SENT
                                                        │   SKIP    → SKIPPED
                                                        ├ 6. finally 잠금 해제
                                                        └ 7. 커밋 뒤 → FCM 푸시 (10절. 수신 알림 끔·기기 없음이면 생략)
앱: 푸시 탭 → 메인 API로 메시지 조회 (기존 채팅 흐름). 답장하면 다음 스캔에서 "응답함"으로 반영
```

스캔 잡과 발송 잡은 서로를 모른다. 둘 사이는 계획 테이블뿐이라 주기를 따로 둘 수 있다.

## 3. 스캔 잡 규칙 (278)

역할 분담: **거르기는 SQL(DB), 보낼 시각 계산은 Java(`SendTimeRule`, 순수 클래스·단위 테스트)**. Reader가 DB에서 거른 대상만 읽어야 청크·커밋이 낭비되지 않는다 (대화방 전부 읽고 Processor에서 거르는 안은 버림).

- 대상: 메시지가 있는 대화 중 아래 조건을 만족하는 것. 본문은 보지 않는다.
- **기준 시각 = max(마지막 메시지 시각, 마지막 선제발화 계획의 send_at)**. 마지막 메시지만 기준으로 하면 SKIPPED·무응답 뒤 다음 스캔에 바로 다시 걸려 매시간 FastAPI를 부르게 된다. 시도 시각을 기준에 넣으면 SKIP 뒤에도 N~M시간 쉬고, 무응답 배수도 이 위에서 계산된다.
- 보낼 시각 = 기준 시각 + random(N, M) × 무응답 배수. N·M은 캐릭터 테이블 컬럼(수다스러운 캐릭터는 짧게). 하드코딩 금지.
- 무응답 배수: "마지막 사용자 메시지 이후 SENT인데 `replied = false`인 계획 수"가 연속 무응답 횟수. 1회면 ×2, 2회면 ×4, 3회면 계획을 만들지 않는다(사용자가 먼저 말 걸 때까지 중단). 사용자가 답하면 그 뒤 계획만 세므로 자동으로 0.
- 계산한 시각이 이미 지났으면 **지금으로 당긴다**. 정상 운영에선 생기지 않고 첫 배포·서버 다운 뒤 첫 스캔에서만 생긴다 (오래 방치된 사용자일수록 먼저 말을 건다).
- 야간(기본 23~08시, 설정값)에 걸리면 그날 또는 다음날 08시로 미룬다. 지금으로 당긴 뒤에도 적용.
- **회원당 하루 1건** (팀 결정 2026-11-09): 캐릭터(대화방)·트리거(IDLE·SCHEDULE)를 가리지 않고 회원에게 하루 한 통만 보낸다. "하루"는 **보낼 시각(`send_at`)의 서비스 날짜**(`peachtalk.proactive.zone`, 기본 Asia/Seoul)이고, 나갈 예정(PLANNED)·나간(SENT) 계획만 센다. SKIPPED·CANCELED는 메시지가 나가지 않았으므로 세지 않는다. 같은 날 겹치면 일정이 우선이다 (11절).
  - 버린 기준: "최근 24시간 안에 **만든**(`created_at`) 계획 없음"(278 첫 구현). 야간에 만들어 다음날 08:00으로 미룬 계획 뒤, 만든 지 24시간이 지난 같은 날 저녁에 한 건이 더 나갈 수 있고, 미리 만드는 일정 계획과 날짜가 어긋난다.
  - 확인은 두 번: 스캔 SQL이 "오늘 날짜에 PLANNED·SENT가 있는 회원"을 제외하고, 계산한 보낼 시각이 내일로 넘어가는 경우(야간·N~M 랜덤)를 위해 Processor가 **그 보낼 시각의 날짜**로 한 번 더 본다 (`DailyPlanLimit`).
- 같은 회원의 대화방이 여럿이면 가장 최근 대화 하나만. 알림 끈 회원(`members.proactive_enabled = false`)·탈퇴·정지 회원 제외. N·M은 `characters.proactive_min_hours`·`proactive_max_hours` (V15). 같은 대화에 PLANNED가 이미 있으면 만들지 않는다 (DB 부분 고유 인덱스가 최종 보장). 일정 기반 계획(11절)도 PLANNED·하루 1건 계산에 같이 들어간다.

구현(batch 모듈 `proactive` 패키지): `ProactiveScanScheduler`(매시간 정각 `peachtalk.proactive.scan-cron`, 실행 시각을 `runAt` 파라미터로 넣어 매번 새 JobInstance) → `proactiveScanJob` → (`scheduleScanStep`, 11절) → `scanStep`(chunk 100): `JdbcCursorItemReader`(위 조건을 SQL로 거름. 커서라 Writer가 PLANNED를 넣어도 읽을 목록이 안 밀림) → `ItemProcessor`(`SendTimeRule.decide` → 보낼 날짜의 하루 1건 확인 → `ProactivePlan`) → `ItemWriter`(`ProactivePlanRepository.saveAll`). 규칙은 `SendTimeRuleTest` 10개, 하루 1건은 `ProactiveScanSqlTest`(스캔 SQL, 실제 DB)·`DailyPlanLimitTest`(날짜 경계·상태, 실제 DB)·`ScanTargetProcessorTest`로 검증.

## 4. 발송 잡 (279)

구현(batch `proactive` 패키지): `ProactiveSendScheduler`(매분 `peachtalk.proactive.send-cron`, "시각 지난 PLANNED 있나" `exists` 1행만 보고 있을 때만 `JobOperator`로 실행) → `proactiveSendJob` → `sendStep`(**Tasklet**) → `ProactiveSendService.send(plan)`.

- **Tasklet인 이유**: 계획마다 "잠금 → FastAPI → 저장 → finally 해제"가 한 덩어리라 Reader/Processor/Writer로 쪼개면 잠금의 try/finally가 갈라진다. 청크 1은 청크 모델의 이점(모아서 커밋)이 없다. Tasklet은 `execute()` 1번 = 계획 1건 = 트랜잭션 1개이고 `CONTINUABLE`로 반복한다. 메타 기록은 `write_count`=보낸 수, `filter_count`=건너뜀·취소 수.
- 계획 하나의 처리: `chat:lock:{conversationId}`를 값 `proactive:{planId}`로 잡음 → 못 잡으면(사용자 대화 중) **CANCELED** → 페르소나(`Persona.of`, 닉네임 단락 포함)·최근 이력 40개 조립(`trigger`는 계획의 `trigger_type`에 따라 IDLE 또는 SCHEDULE) → `POST /proactive` → `MESSAGE`면 ASSISTANT 메시지 저장·**SENT**, `SKIP`·`BLOCKED`(출력 차단)면 **SKIPPED** → `finally` 해제.
- **실패 정책**: FastAPI 연결 실패·시간 초과·오류 응답은 재시도하지 않고 **CANCELED**. 다음 스캔이 이 계획의 `send_at` 기준으로 N~M시간 뒤 새 계획을 만든다 (PLANNED로 두면 FastAPI가 오래 죽었을 때 매분 같은 실패와 메타 기록이 쌓인다).
- 잠금: `ChatReplyLock`을 api → common으로 옮겨 재사용. TTL은 215와 같음(읽기 30초 + 30초). 메인 API는 잠금 값이 `proactive:`로 시작하면 409 `CHAT_PROACTIVE_IN_PROGRESS`로 구분한다. 앱은 "캐릭터가 먼저 말 거는 중" 표시 + 잠시 뒤 자동 재전송(재전송 전 대화 목록 갱신).
- 잠금을 쥔 동안 사용자 메시지는 저장되지 않으므로 "저장 직전 재확인"은 필요 없다.
- 한계: Tasklet 트랜잭션이 FastAPI 대기(최대 30초) 동안 DB 커넥션 하나를 잡는다. 계획을 순서대로 처리하므로 커넥션 1개뿐. 스케줄러 스레드가 1개라 발송 잡이 도는 동안 스캔 잡은 기다렸다 돈다.
- 서버 2대가 되면 같은 계획을 둘 다 집을 수 있다. 그때 `FOR UPDATE SKIP LOCKED` 또는 상태 선점 UPDATE 추가. 지금은 1대라 미적용.
- `AI_CLIENT=fake`면 `FakeProactiveAiClient`가 항상 `MESSAGE`를 준다 (`peachtalk.proactive.fake-result=SKIP`이면 SKIP). SCHEDULE 요청이면 일정 ID·버전을 본문에 넣은 가짜 메시지를 준다. 푸시(FCM)는 10절.

## 5. FastAPI 계약 (FastAPI 구현 305, 2026-11-10 로컬 연동 확인. 상세는 Notion API 명세서 `chat | AI 대화` → `/proactive`)

`/chat`과 거의 같고 세 가지만 다르다: 사용자 메시지가 없다, 응답에 SKIP이 있다, 부르는 쪽이 배치다.

```
POST /proactive  (이름은 배치 제안. 바뀌면 peachtalk.ai.proactive-path만 수정)
요청: { userId, characterId,
        history: [ … ] (≤40개, /chat과 같음. 이전 선제발화도 assistant로 포함),
        persona: { name, profile(그룹 배경 + 캐릭터 프로필 + [대화 상대] 닉네임 단락), version },
        trigger: { type: "IDLE", idleHours }                  ← 왜 말 거는지 힌트. 마지막 대화 뒤 경과 시간
              또는 { type: "SCHEDULE", eventId, versionId } }  ← 일정 기반(321). 일정 API의 event_id·version_id
응답 200: { result: "MESSAGE", message: { text, emotion } }
      또는 { result: "SKIP", reason }                                  ← 할 말 없음, 일정이 바뀜·취소됨(stale), 기억 처리 중(hold) → SKIPPED
      또는 { result: "BLOCKED", blocked: { stage: "OUTPUT", code, message } }   ← /chat과 같은 형식 → SKIPPED
오류: /chat과 같은 { code, message } — 422 VALIDATION_ERROR, 502 PERSONA_UPSTREAM_ERROR, 503 PERSONA_NOT_CONFIGURED, 504 PERSONA_TIMEOUT → 배치는 CANCELED
```

기억 담당과 합의(81, `ai-service/docs/memory-context-contract.md` 12절): 장기기억은 예정 일정만 쓴다(의미 검색 없음), 생성된 선제발화는 기억 추출 대상(`memory_jobs`)에 넣지 않는다. SCHEDULE 트리거면 FastAPI가 `versionId`로 발화 직전 확인(`check_proactive`)을 하고 stale·hold·unavailable이면 `SKIP`으로 답한다. 미정: `usage`를 돌려줄지, `/proactive` 구현(305).

프롬프트에 "할 말이 없으면 SKIP" 기준을 분명히 적어야 한다 (LLM은 할 말을 지어내는 경향이 있다).

## 6. 계획 테이블 (초안)

| 컬럼 | 설명 |
| --- | --- |
| id | PK |
| conversation_id | 대화 (user × character) |
| send_at | 보낼 시각 |
| status | PLANNED · SENT · SKIPPED · CANCELED |
| trigger_type | IDLE · SCHEDULE(321) |
| schedule_id, schedule_version | SCHEDULE 계획일 때 일정 API의 `event_id`·`version_id` (둘 다 BIGINT, V18). IDLE이면 NULL |
| sent_message_id | SENT일 때 저장한 메시지 ID |
| replied | 사용자가 답했는지 (무응답 배수·효과 측정용) |
| created_at | |

**스키마는 `public`** (278에서 결정, `V14__create_proactive_plans.sql`). 이유: 발송 잡·관리자 API가 `messages`·`conversations`와 같이 읽고 `sent_message_id`가 `messages`를 참조한다. `batch` 스키마는 Spring Batch 메타 테이블 전용으로 남긴다. 엔티티 `ProactivePlan`은 api·batch가 같이 쓰므로 common에 둔다.
DB 제약: 같은 대화에 PLANNED 하나만(부분 고유 인덱스 `WHERE status = 'PLANNED'`), SENT면 `sent_message_id` 필수, 발송 폴링용 `(status, send_at)` 인덱스. V18(321): SCHEDULE이면 `schedule_id`·`schedule_version` 필수, 같은 일정·버전으로 PLANNED·SENT 하나만(부분 고유 인덱스 `ux_proactive_plans_schedule_active`).

## 7. batch 스키마 (277)

- `spring.batch.jdbc.table-prefix=batch.BATCH_`: JobRepository가 SQL에서 쓰는 테이블 이름. 뒤의 `BATCH_`는 Spring Batch 기본 이름이라 남긴다.
- 메타 테이블 생성 스크립트는 Boot가 `table-prefix`를 반영해 주지 않는다 (Boot 기본 스크립트는 `public`에 만들고, 오류는 `continueOnError`로 조용히 넘어간다 — 277에서 확인). 그래서 Spring Batch의 `schema-postgresql.sql`을 `batch/src/main/resources/db/batch/`에 복사해 맨 위에 `CREATE SCHEMA IF NOT EXISTS batch`를 넣고 테이블·시퀀스 이름에 `batch.`를 붙였다. `spring.batch.jdbc.schema`가 그 파일을 가리키고 `initialize-schema=always`로 뜰 때마다 실행한다 (이미 있으면 오류 무시).
- 버린 대안: Boot의 `BatchDataSourceScriptDatabaseInitializer`를 상속해 스크립트 실행 직전에 스키마를 만들고 `BATCH_`를 바꿔 끼우는 Java 설정. 동작은 하지만 Boot 내부 클래스에 기대는 코드가 늘어난다. SQL 복사본은 Flyway처럼 "DDL은 파일"이라 읽기 쉽고, Spring Batch를 올릴 때 원본과 맞추면 된다.
- Boot 4.1부터 `spring-boot-starter-batch`에 JDBC 저장소(`spring-boot-batch-jdbc`)가 빠져 있어 따로 넣어야 메타 테이블이 DB에 남는다. 없으면 메모리 저장소로 돌아 재시작 시 실행 기록이 사라진다.
- Flyway는 api에만. 배치는 public 스키마를 만들지 않는다.

## 8. 나중에 할 것

- 가만히 있는 사용자에게 "입력 중" 먼저 알리기 (FCM 데이터 신호).
- 효과 측정: `replied` 비율로 N·M 조정.
- 통계 집계 잡: 지금은 없다. 관리자 대시보드(S15P31C109-343)는 요청 때 SQL로 바로 센다. 날짜별 추이 통계가 필요해지면 이 서버에 집계 잡을 두고, 결과 테이블은 public, 날짜별 삭제+삽입을 한 트랜잭션으로 한다.

## 9. 아키텍처 문서와 다른 점

`architecture_latest.md` v6(2026-11-09)에 반영했다: 흐름 4를 "마지막 대화 시각 기준 스캔 → 계획 → 발송"으로 바꾸고 일정·기억은 첫 버전에서 제외했음을 명시. 전체 구성 그림(png)은 아직 v3라 배치 서버의 Redis 잠금·`/proactive`·`batch` 스키마 연결이 그림에 없다. 280(푸시)의 FCM 직접 발송·`push_tokens` 테이블·알림 설정 API는 v6에 "예정"으로만 있어 갱신이 필요하다.

321(일정 기반)로 달라진 점 (아키텍처 문서는 322에서 갱신): 흐름 4의 "첫 버전은 마지막 대화 시각만 보고 … 일정 기반은 81 연동 때 추가"가 구현됐다. 스캔 잡에 일정 스텝이 생겨 **배치 서버 → FastAPI `GET /memory/schedules`** 호출이 추가됐고(한눈에 보기·구성 요소 표에 없음), `/proactive` 계약의 `trigger`에 `{ type: "SCHEDULE", eventId, versionId }`가 추가됐다. 흐름 4의 "회원당 24시간 1건"은 "회원당 하루 1건(보낼 시각의 서비스 날짜 기준, 일정 포함·일정 우선)"으로 바뀌었다 (아키텍처 문서에는 아직 예전 문구).

## 10. 푸시 알림 (280)

메시지가 저장된 뒤 회원의 기기로 FCM(Firebase Cloud Messaging, 구글의 푸시 전달 서비스) 알림을 보낸다. 앱이 알림을 누르면 그 대화로 이동한다.

### 흐름 (토큰 등록 → 발송)

```
0. Firebase 프로젝트에 앱(com.peachtalk.app) 등록 → 앱 빌드에 google-services.json, 배치 서버에 서비스 계정 키(JSON)
1. 앱 → FCM: 설치·로그인 때 기기 토큰 발급 (앱 삭제·재설치·갱신 때 바뀐다)
2. 앱 → 메인 API: POST /api/members/me/push-tokens {token, platform}   (로그아웃 때 DELETE /api/members/me/push-tokens/{token})
3. 배치 발송 잡: SENT 커밋 뒤 → 회원 토큰 전부에 FCM 멀티캐스트 (title=캐릭터 이름, body=본문 앞 100자, data={conversationId, characterId, messageId})
4. FCM → 폰: 알림 표시. 앱이 탭하면 data의 conversationId로 대화 화면 → 메인 API로 메시지 조회
```

| 항목 | 결정 | 이유 |
| --- | --- | --- |
| 발송 경로 | 배치 서버가 Firebase Admin SDK(`firebase-admin`)로 FCM을 직접 부른다. 클라이언트는 `PushClient`(`fake`/`fcm`, `PUSH_CLIENT`) | Expo 푸시 서비스는 EAS 계정·영수증 확인 2단계가 더 붙고, 서버는 어차피 Firebase 프로젝트가 필요하다. 선제발화 외 다른 알림도 같은 클라이언트로 보낼 수 있다 |
| 토큰 저장 | `public.push_tokens`(V16, 엔티티 `PushToken`은 common). 회원당 여러 기기, 토큰 UNIQUE. 같은 토큰을 다른 회원이 등록하면 그 회원으로 옮긴다(upsert) | 기기 공유·재로그인 때 이전 회원에게 알림이 가면 안 된다. 탈퇴하면 그 회원의 토큰은 탈퇴 트랜잭션 안에서 모두 지운다 |
| 발송 시점 | **DB 커밋 뒤**(`TransactionSynchronization.afterCommit`). 토큰·설정은 트랜잭션 안에서 읽고, FCM 호출만 커밋 뒤 | 앱이 알림을 누르면 메시지를 조회하는데, 트랜잭션 안에서 보내면 알림이 커밋보다 먼저 도착하거나, 롤백된 메시지의 알림이 남는다. 발송 잡은 Tasklet이라 계획 1건 = 트랜잭션 1개 |
| 설정 플래그 2개 | `members.proactive_enabled`(V15): "캐릭터 선제 발화 알림". 끄면 스캔에서 빠져 메시지 자체를 안 만든다. `members.push_enabled`(V16): "새 메시지 수신 알림". 끄면 메시지는 저장되고 푸시만 안 간다. `GET`·`PATCH /api/members/me/notification-settings` | 앱 알림 설정 화면(`NotificationSettingsScreen`)의 토글 2개에 그대로 대응한다 |
| 실패 정책 | 푸시 실패(인증·네트워크·토큰별 일시 오류)는 WARN 로그만, 계획은 SENT 유지. FCM이 `UNREGISTERED`·`INVALID_ARGUMENT`로 답한 토큰은 지운다 | 메시지는 이미 저장돼 앱을 열면 보인다. 죽은 토큰을 두면 매번 실패 로그가 쌓인다 |
| 죽은 토큰 삭제 | `PushTokenCleanupService`(`REQUIRES_NEW`)로 새 트랜잭션에서 지운다 | afterCommit 안에서 쓴 DB 변경은 더 이상 커밋되지 않는다 (Spring 규칙) |

- 서비스 계정 키: `batch/.env`의 `FCM_SERVICE_ACCOUNT_FILE`(절대 경로). `PUSH_CLIENT=fcm`인데 비어 있으면 서버가 뜨지 않는다. 키 파일은 저장소 최상위 `private/` 폴더(폴더째 `.gitignore`)에 두고 절대 커밋하지 않는다. 앱용 `frontend/google-services.json`은 APK에 그대로 들어가는 공개 설정이라 커밋한다 (비밀 키와 다르다).
- 테스트: `ProactivePushServiceTest`(커밋 전 미발송·커밋 뒤 발송, 설정 끔·기기 없음 생략, 실패 무시, 죽은 토큰 삭제, 본문 자르기), `ProactiveSendServiceTest`(SENT일 때만 푸시 예약), api `MemberNotificationTest`(토큰 등록·이동·삭제, 설정 조회·수정), `MemberWithdrawServiceTest`(탈퇴 시 토큰 삭제·409면 유지). 모두 FCM 없이 돈다.
- 앱 쪽(같은 280에서 구현, `frontend/src/services/pushService.ts`): `expo-notifications`로 FCM 기기 토큰을 받아 로그인·가입·자동 로그인 뒤 등록하고 토큰이 바뀌면 다시 등록, 로그아웃 직전에 삭제. 알림 탭 → `characterId`로 채팅방 이동(앱이 꺼져 있었으면 로그인·캐릭터 목록 준비 뒤). 알림 설정 화면의 토글 2개를 설정 API에 연결. 채팅 409 `CHAT_PROACTIVE_IN_PROGRESS`면 "입력 중" 표시를 둔 채 3초마다 자동 재전송. Expo Go(Android)는 원격 푸시를 지원하지 않아 푸시만 건너뛰며, 알림 확인은 개발용 빌드(`npx expo run:android`)에서 한다.

## 11. 일정 기반 선제발화 SCHEDULE (321)

사용자가 대화에서 말한 일정("내일 면접")에 맞춰 캐릭터가 먼저 말을 건다. 일정은 기억 모듈(81, 담당 윤성용)이 사용자 메시지에서 뽑아 `ai` 스키마에 저장하고, 배치는 FastAPI의 일정 API로만 읽는다 (`ai` 스키마를 직접 읽지 않는다). 계약은 `ai-service/docs/memory-context-contract.md` 12절.

### 흐름

```
스캔 잡(매시간) ─ 1. scheduleScanStep (Tasklet → SchedulePlanService)
                 │    ├ 대상 대화방 조회 (SQL)
                 │    ├ 대화방마다 FastAPI GET /memory/schedules?user_id=&character_id=&from=오늘&to=내일
                 │    ├ 일정마다 보낼 시각 계산 (ScheduleSendTimeRule) → 2시간 안에 보낼 것만
                 │    ├ 같은 일정·버전으로 이미 만든 계획이 있으면 제외
                 │    └ 대화방당 가장 이른 것 하나를 PLANNED 저장 (trigger_type=SCHEDULE, schedule_id=event_id, schedule_version=version_id)
                 │       · 회원당 하루 1건: 같은 회원에게 그날 이미 나갔거나(SENT) 일정 계획이 잡혀 있으면 만들지 않는다
                 │       · 같은 회원의 그날 IDLE PLANNED(다른 대화방 포함)는 CANCELED로 바꾸고 넣는다 (일정 우선)
                 └ 2. scanStep (IDLE, 3절) ← 일정 스텝이 어떻게 끝나든 돈다
발송 잡(매분)   ─ 시각 된 PLANNED → POST /proactive { …, trigger: { type: "SCHEDULE", eventId, versionId } }
                    FastAPI가 versionId로 직전 확인: 일정이 바뀜·취소됨·기억 처리 중이면 SKIP → SKIPPED
```

### 규칙

| 항목 | 결정 | 이유 |
| --- | --- | --- |
| 보낼 시각 | 일정 당일 **09:00**. 시각이 있는 일정도 그날 아침 한 번만. 일정 시각이 09:00 이전(정각 포함)이면 **전날 20:00**. 둘 다 설정값 | 기억 담당과 합의(11/09). 09:00 일정에 09:00에 보내면 동시에 도착하므로 정각도 이른 일정으로 본다 |
| 지난 시각 | 계산한 시각이 이미 지났으면 지금으로 당긴다 (당일에 말한 일정, 스캔이 늦은 경우). 야간(23~08시)이면 아침으로 미룬다 (IDLE과 같은 `QuietHours`) | 3절과 같은 규칙 |
| 지난 일정 | 그렇게 정한 시각이 일정 시작(시각 없으면 그날 끝) 이후면 계획을 만들지 않는다 | 끝난 일정에 "화이팅"이라고 하지 않는다 |
| 조회 대상 | 수신 켠(`proactive_enabled`) ACTIVE 회원의 대화방 중 **최근 30일 안에 사용자 메시지가 있는 방**(`schedule-recent-days`), 일정 PLANNED가 없는 방. 주기는 기존 스캔과 같은 매시간 | 일정 API가 회원 × 캐릭터 단위라 대화방 수만큼 부른다. 오래 떠난 사용자까지 매시간 부르지 않는다. 당일에 말한 일정도 다음 정각에 잡힌다 |
| 미리 만들지 않는다 | 보낼 시각이 **2시간 안**(`schedule-plan-ahead`)으로 들어왔을 때만 계획한다 | 대화방당 PLANNED는 하나(V14)라, 며칠 전에 만들면 그동안 그 방의 IDLE 선제발화가 멈춘다. 늦게 만들수록 일정 버전도 최신이다 |
| 회원당 하루 1건 | 일정 계획도 3절의 하루 1건에 들어간다 (팀 결정 11/09). 새 일정 계획의 보낼 날짜에 같은 회원(모든 대화방)의 계획이 있으면: **SENT**(이미 나감) → 만들지 않는다 / **PLANNED SCHEDULE**(먼저 잡힌 일정) → 만들지 않는다 / **PLANNED IDLE** → 취소하고 일정 계획을 넣는다. 이렇게 건너뛴 일정은 계획을 만들지 않으므로 재시도 횟수에 들어가지 않는다 | 하루에 여러 캐릭터가 번갈아 말을 걸면 알림이 스팸처럼 느껴진다. 일정은 사용자가 직접 말한 것이라 "뭐해?"(IDLE)보다 우선한다 |
| IDLE과 겹칠 때 | 인덱스는 그대로 두고 **일정 우선**: 같은 대화방의 IDLE PLANNED는 날짜와 상관없이 취소(대화방당 PLANNED 1개라 비켜야 넣을 수 있다), 다른 대화방의 IDLE PLANNED는 같은 날 것만 취소. 일정 스텝이 IDLE 스텝보다 먼저 돌고, 그날 일정 PLANNED가 있으면 IDLE 스캔 SQL이 그 회원을 건너뛴다 | 짧은 간격으로 두 통을 보내지 않는다. 버린 대안: 인덱스를 트리거별로 나눠 둘 다 보내기 |
| 중복 방지 | 같은 일정·버전으로 PLANNED·SENT가 있으면 만들지 않는다. 조회로 거르고 DB 부분 고유 인덱스(V18)가 최종 보장. 일정이 고쳐져 버전이 바뀌면 새 일정으로 본다 | V14의 "대화방당 PLANNED 1개"와 같은 방식 |
| 재시도 | SKIPPED·CANCELED로 끝난 일정은 다음 스캔이 다시 계획한다 (지난 시각이므로 "지금"). 같은 일정·버전당 **최대 3번** | FastAPI는 기억 처리 중(hold)도 SKIP으로 답해 배치가 구분할 수 없다. 횟수 제한이 없으면 "할 말 없음"인 일정을 일정이 지날 때까지 매시간 부른다 |
| 무응답 제한 미적용 | "연속 무응답 3회면 중단"은 SCHEDULE에 적용하지 않는다 (하루 1건은 위 행대로 적용한다) | 기억 담당과 합의. 일정은 사용자가 직접 말한 것이다. 반대로 SCHEDULE 계획은 IDLE의 하루 1건·무응답 계산에 포함된다 (SQL이 트리거를 가리지 않음) |

### 구현 (batch `proactive.schedule` 패키지)

- `ScheduleClient`(`fake`/`fastapi`, 설정 `peachtalk.ai.schedule-client` = `.env`의 `SCHEDULE_CLIENT`, 없으면 `AI_CLIENT`를 따름). 일정만 실제 FastAPI에서 읽고 메시지는 가짜로 만들 수 있게 스위치를 나눴다 (`/proactive`(305)가 없던 동안 쓰려고 나눈 것. 지금은 둘 다 `fastapi`로 둘 수 있다). 일정 API는 snake_case(`event_id`·`version_id`·`event_date`·`event_time`)이고 배치는 내용(`content`)을 읽지 않는다. `FakeScheduleClient`는 기본이 일정 없음이고 `peachtalk.proactive.fake-schedule-days-ahead=0`(오늘)·`1`(내일)이면 대화방마다 가짜 일정 하나를 준다.
- `ScheduleScanTargetQuery`(SQL로 대상 거르기) → `SchedulePlanService.planAll`(조회·계산·저장) → `ScheduleSendTimeRule`(순수 Java 시각 규칙). 하루 1건은 IDLE 스캔과 같은 `DailyPlanLimit`(회원의 그날 PLANNED·SENT 계획 조회)으로 저장 직전에 확인한다. 보낼 날짜가 정해져야 볼 수 있어 대상 SQL이 아니라 여기서 본다. `scheduleScanStep`은 **Tasklet**: 대화방마다 외부 호출이 끼는 처리라 반복문 하나가 단순하다 (발송 잡과 같은 이유).
- 잡 연결: `start(scheduleScanStep).on("*").to(scanStep)`. 일정 스텝이 실패해도 IDLE 스캔은 돈다.
- 발송: `ProactiveSendService`가 계획의 `trigger_type`으로 `Trigger.idle(...)` 또는 `Trigger.schedule(eventId, versionId)`를 고른다. 값이 없는 칸은 JSON에 넣지 않는다.
- `QuietHours`: `SendTimeRule` 안에 있던 야간 규칙을 꺼내 두 규칙이 같이 쓴다.

### 실패 정책·한계

- 일정 조회 실패(연결 실패·시간 초과·503 `DB_UNAVAILABLE`): 그 회차의 일정 계획을 **멈춘다** (남은 대화방을 부르지 않음). FastAPI가 죽었을 때 대화방 수 × 연결 대기를 피한다. 이미 만든 계획은 유지되고 다음 스캔이 다시 본다. IDLE 스캔은 그대로 돈다.
- 스캔 1번이 트랜잭션 1개라 일정 조회를 기다리는 동안 DB 커넥션 하나를 잡는다. 대상을 SQL로 먼저 줄이는 것으로 버틴다. 대화방이 많아지면 청크로 바꾼다.
- 하루 1건 때문에 못 보내는 일정이 생긴다: 같은 날 일정이 둘 이상이면(같은 방이든 다른 캐릭터 방이든) 먼저 잡힌 하나만 보낸다. IDLE 메시지가 이미 나간 날 뒤늦게 잡힌 일정(그날 말한 일정, 전날 20:00에 보내려던 이른 일정)도 그날은 보내지 않는다. 전날 저녁을 놓친 이른 일정은 당일 아침 08:00(야간 끝)이 일정 시작 전일 때만 그때 나간다.
- 하루 1건으로 건너뛴 대화방도 일정 API는 매시간 부른다 (보낼 날짜를 알아야 판단할 수 있어서). 대화방이 많아지면 "오늘 이미 받은 회원"을 대상 SQL에서 먼저 뺀다.
- 30일 넘게 대화가 없던 대화방의 일정은 잡지 못한다.
- 실제 메시지 생성 확인 (2026-11-10, 로컬): 배치 발송 잡을 실제 FastAPI `/proactive`(305)에 붙여 IDLE 계획 4건을 돌렸다. MESSAGE 1건은 ASSISTANT 메시지 저장·SENT, SKIP 3건(기억 처리 중 1, 이어갈 화제 없음 2)은 SKIPPED. BLOCKED 응답과 SCHEDULE 트리거는 실제 연동으로 돌려 보지 않았다 (양쪽 단위 테스트만 있다). 로컬 기본값은 그대로 `AI_CLIENT=fake`.
- 테스트: `ScheduleSendTimeRuleTest`(시각 규칙), `SchedulePlanServiceTest`(중복·재시도·일정 우선·회원당 하루 1건·조회 실패, Mockito), `FastApiScheduleClientTest`(쿼리·응답 형식, 가짜 서버), `ScheduleScanTargetQueryTest`(대상 SQL, 실제 DB), `ProactiveSendServiceTest`·`ProactiveRequestJsonTest`(SCHEDULE 트리거).
