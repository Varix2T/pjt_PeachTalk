# 피치톡 메인 API 서버 (backend)

Spring Boot 메인 API 서버. 회원·인증, 채팅, 구독·결제, 관리자 API(캐릭터 관리부터. 나머지는 에픽 S15P31C109-335에서 추가)를 담당하고 PostgreSQL `public` 스키마를 읽고 쓴다.
선제발화 배치 서버(`batch/`)도 이 폴더에 있다 (아래 "배치 서버").
전체 구성은 [docs/architecture/architecture_latest.md](../docs/architecture/architecture_latest.md) 참고.

| 항목 | 값 |
| --- | --- |
| Java | 21 |
| Spring Boot | 4.1.1 |
| 빌드 | Maven 멀티모듈 (`./mvnw`, 아래 "모듈 구조") |
| DB | PostgreSQL + JPA + Flyway (V1~V10), Redis (Refresh Token·채팅 잠금) |
| 기본 경로 | `/api` (헬스체크: `GET /api/health`) |

로컬 실행 절차는 [docs/local-db-setup.md](docs/local-db-setup.md) 참고.

## 모듈 구조

선제발화 배치 서버를 별도 Spring Boot 서버로 띄우기 위해 Maven 멀티모듈로 나눴다 (S15P31C109-266). 명령은 `backend/`에서 그대로 친다 (`./mvnw test`, `./mvnw package`). 부모가 자식을 의존 순서대로 빌드한다.

```text
backend/
├── pom.xml      부모. packaging=pom, 모듈 목록, 버전(properties·BOM)만. 의존성은 자식 각자
├── common/      api·batch가 같이 쓰는 테이블의 엔티티·리포지토리 (user·character·chat). 라이브러리 jar
├── api/         메인 API 서버. 지금까지의 src 전부 + Flyway 마이그레이션 + 테스트. 실행 jar (api/target/*.jar)
└── batch/       선제발화 배치 서버 (S15P31C109-277). common 엔티티로 public을 읽고, 잡 실행 기록은 batch 스키마에 둔다. 실행 jar (batch/target/*.jar)
```

- `common`에 두는 기준: **두 서버가 같이 쓰는 테이블만.** 한쪽만 쓰는 것(구독·결제는 api만)은 그 서버 모듈에 둔다. 배치가 필요해지면 그때 옮긴다 (패키지는 같고 폴더만 이동).
- 엔티티는 다른 영역을 객체가 아닌 ID(`Long`)로 참조하므로 영역 단위로 나눌 수 있다.
- `common`은 `spring-boot-starter-data-jpa`와 PostgreSQL 드라이버만 의존한다. `spring-boot-maven-plugin`은 main 클래스가 있는 `api`·`batch`에만 둔다.
- Flyway 마이그레이션은 `api`에만 있다 (스키마 주인은 메인 API). 배치는 `public`을 만들지 않고 읽기만 하며, 자기 잡 실행 기록용 `batch` 스키마만 직접 만든다 (아래 "배치 서버").
- `.env`는 모듈마다 둔다: `api/.env`, `batch/.env` (각 모듈의 `application-local.properties`와 테스트가 작업 폴더 기준으로 읽는다).

## 배치 서버 (batch)

선제발화(캐릭터가 먼저 말 걸기) 배치 서버 (S15P31C109-277~280, 설계는 [docs/proactive-message.md](docs/proactive-message.md)). 메인 API와 같은 DB·Redis를 쓰지만 별도 프로세스로 뜬다. HTTP 요청은 받지 않는다.

| 항목 | 값 |
| --- | --- |
| 의존성 | `peachtalk-common`, `spring-boot-starter-batch` + `spring-boot-batch-jdbc`(메타 테이블을 DB에 두는 JDBC 저장소. Boot 4.1부터 starter에서 빠져 따로 넣는다), Redis, `firebase-admin`(FCM 푸시, 280) |
| 잡 실행 기록 | Spring Batch 메타 테이블(`BATCH_JOB_INSTANCE` 등)을 **`batch` 스키마**에 둔다. `public`은 메인 API의 Flyway가, `ai`는 AI 서비스가 소유하므로 섞지 않는다 |
| 메타 테이블 생성 | 서버가 뜰 때 `batch/src/main/resources/db/batch/schema-postgresql.sql`을 실행한다 (Spring Batch 원본 스크립트에 `CREATE SCHEMA`와 `batch.` 접두사를 붙인 복사본). Boot는 `table-prefix`를 스크립트에 반영해 주지 않아서 복사본이 필요하다 |
| 잡 등록·실행 | 스캔 잡 `proactiveScanJob`(278): 매시간 정각(`peachtalk.proactive.scan-cron`) `ProactiveScanScheduler`가 실행 시각을 `runAt` 파라미터로 넣어 띄운다. 스텝 2개: ① 일정 스텝 `scheduleScanStep`(321, Tasklet): 대상 대화방마다 FastAPI `GET /memory/schedules`로 일정을 읽어 당일 아침(이른 일정은 전날 저녁)에 보낼 SCHEDULE 계획 저장 ② IDLE 스텝 `scanStep`: Reader(SQL로 대상 대화방 조회) → Processor(`SendTimeRule`로 보낼 시각 계산) → Writer(`proactive_plans`에 저장). 일정 스텝이 실패해도 IDLE 스텝은 돈다. 발송 잡 `proactiveSendJob`(279): 매분(`send-cron`) `ProactiveSendScheduler`가 "시각 지난 PLANNED 있나"만 보고 있을 때만 띄운다. Tasklet이 계획을 하나씩 잠금(`chat:lock`) → FastAPI `POST /proactive` → ASSISTANT 메시지 저장(SENT) / SKIPPED / CANCELED → SENT면 커밋 뒤 FCM 푸시(280, `ProactivePushService`). 서버는 스케줄러 스레드 덕에 종료하지 않고 상주한다 |
| 선제발화 설정 | `peachtalk.proactive.quiet-start`·`quiet-end`·`zone`(야간이면 아침으로 미룸), `scan-cron`, `send-cron`, `fake-result`(fake 클라이언트 응답 MESSAGE/SKIP). 일정 기반(321): `schedule-morning-time`(09:00)·`schedule-evening-time`(20:00)·`schedule-plan-ahead`(2h, 보낼 시각이 이 안에 들어온 일정만 계획)·`schedule-recent-days`(30, 최근 대화한 방만 조회)·`fake-schedule-days-ahead`(fake 일정: 비우면 없음, 0 오늘, 1 내일), 일정 조회 클라이언트 `peachtalk.ai.schedule-client`(`.env`의 `SCHEDULE_CLIENT`, 없으면 `AI_CLIENT`를 따름)·`schedules-path`. FastAPI 호출은 `peachtalk.ai.client`(fake/fastapi)·`base-url`·`proactive-path`·`connect-timeout`·`read-timeout` (api와 같은 이름, `.env`의 `AI_CLIENT`·`AI_BASE_URL`). 캐릭터별 간격 N~M은 `characters.proactive_min_hours`·`proactive_max_hours`, 회원 수신 여부는 `members.proactive_enabled` (V15) |
| 푸시 설정 | `peachtalk.push.client`(`.env`의 `PUSH_CLIENT`): `fake`(기본. 보내지 않고 로그만) / `fcm`(Firebase Admin SDK로 실제 발송). `fcm`이면 `FCM_SERVICE_ACCOUNT_FILE`에 Firebase 서비스 계정 키(JSON) 절대 경로가 필요하고, 비어 있으면 서버가 뜨지 않는다. 키 파일은 저장소 최상위 `private/` 폴더(폴더째 `.gitignore`)에 두고 절대 커밋하지 않는다. 기기 토큰은 `public.push_tokens`(V16, 메인 API가 등록·삭제), "새 메시지 수신 알림"은 `members.push_enabled`(V16). 설계는 [docs/proactive-message.md](docs/proactive-message.md) 10절 |
| 이벤트 메시지 잡 | `characterEventSendJob`(S15P31C109-418): 매분(`peachtalk.event.send-cron`) `CharacterEventSendScheduler`가 "시각 된 SCHEDULED 이벤트 / 보내는 중(SENDING)인 이벤트가 있나"만 보고 있을 때만 띄운다. Tasklet이 이벤트를 회원별로 펼치고(`character_event_deliveries`) 1건씩 잠금 → ASSISTANT 메시지 저장 → 커밋 뒤 푸시. 잠금을 못 잡으면 다음 분에 다시, `peachtalk.event.lock-max-attempts`(10)회 넘으면 FAILED. 아래 "캐릭터 이벤트 메시지" |
| Redis | 발송 잡이 대화방 잠금 `chat:lock:{conversationId}`(common `ChatReplyLock`, api와 같은 키)을 잡는다(값 `proactive:…`, 이벤트 메시지는 `event:…`). Redis가 없으면 그 계획은 실패한다 |
| Dockerfile·서버 compose | 미정. 인프라 담당과 함께 추가한다. 서버 실행에 필요한 설정·권한·주의사항은 [docs/batch-server-handoff.md](docs/batch-server-handoff.md) (인프라 인수 자료, S15P31C109-152·330) |

로컬 기동 (DB는 메인 API를 먼저 한 번 띄워 `public` 테이블이 있어야 한다. 배치는 엔티티와 테이블이 맞는지 검사만 한다):

```bash
# 1) DB·Redis 실행 (저장소 최상위 폴더)
docker compose -f ./infra/compose.local.yaml up -d

# 2) backend 폴더에서 배치 서버 실행 (.env는 batch/.env.example을 batch/.env로 복사)
./mvnw -pl batch spring-boot:run
```

확인: `batch` 스키마에 메타 테이블이 생겼는지 본다.

```bash
docker compose -f ./infra/compose.local.yaml exec db psql -U peachtalk -d peachtalk -c '\dt batch.*'
```

정각까지 기다리지 않고 잡을 바로 한 번 돌려 보려면, 뜰 때 잡을 실행하는 옵션을 켜고 잡 이름과 `runAt`을 넘긴다. 두 cron을 `-`로 꺼야 스케줄러 스레드가 안 생겨 잡이 끝나면 종료된다 (안 끄면 상주하며 매분·매시간 잡이 돈다). 같은 `runAt`으로 다시 돌리면 "이미 완료됨"으로 거절된다.

```bash
./mvnw -pl batch -am -DskipTests package
# 스캔: 대상 대화방 → proactive_plans에 PLANNED
java -jar batch/target/peachtalk-batch-0.0.1-SNAPSHOT.jar --spring.batch.job.enabled=true --spring.batch.job.name=proactiveScanJob --peachtalk.proactive.scan-cron=- --peachtalk.proactive.send-cron=- runAt=2026-11-09T10:00
# 일정 기반 계획까지 보려면 가짜 일정을 켠다: 위 명령에 --peachtalk.proactive.fake-schedule-days-ahead=0 (오늘 일정) 추가.
# 최근 30일 안에 대화한 방마다 SCHEDULE 계획이 생긴다 (09:00 전이면 09:00, 지났으면 지금. 23시 이후엔 안 생긴다)
# 발송: 시각 지난 PLANNED → FastAPI(기본 fake) → messages에 ASSISTANT 저장. Redis 필요
java -jar batch/target/peachtalk-batch-0.0.1-SNAPSHOT.jar --spring.batch.job.enabled=true --spring.batch.job.name=proactiveSendJob --peachtalk.proactive.scan-cron=- --peachtalk.proactive.send-cron=- runAt=2026-11-09T10:01
docker compose -f ./infra/compose.local.yaml exec db psql -U peachtalk -d peachtalk -c 'SELECT id, conversation_id, status, trigger_type, schedule_id, schedule_version, send_at, sent_message_id FROM proactive_plans'
```

테스트: `./mvnw -pl batch test` (DB·Redis 필요). `SendTimeRuleTest`(규칙)·`ProactiveSendServiceTest`(발송 상태 전이, Mockito)·`ProactivePushServiceTest`(커밋 뒤 푸시, Mockito)·`ScheduleSendTimeRuleTest`·`SchedulePlanServiceTest`·`FastApiScheduleClientTest`(일정 기반, 321)는 순수 단위 테스트라 DB 없이 돈다. `ScheduleScanTargetQueryTest`는 대상 SQL을 실제 DB로 확인한다 (넣은 행은 되돌린다). 테스트 중 스캔·발송 cron은 surefire 설정으로 꺼 둔다.

테스트 `PeachtalkBatchApplicationTests`도 같은 것을 확인한다 (`./mvnw -pl batch test`, DB 실행 중이어야 한다).

## 패키지 구조

기준 패키지는 `com.peachfive.peachtalk`. **기능(도메인)별로 패키지를 나누고, 각 기능 안을 계층별로 한 번 더 나눈다.**
나중에 배치 서버(선제발화)를 분리할 때 기능 패키지 단위로 옮기기 쉽게 하기 위한 구조다.

아래 트리는 폴더를 이렇게 잡으라는 **예시**다. 여기 적힌 파일을 만들라는 뜻이 아니며, 다른 기능 패키지도 `chat/`과 같은 패턴을 따른다.

```text
com.peachfive.peachtalk
├── PeachtalkApplication.java
├── common/          공용. config(설정 클래스) · controller(여러 기능이 같이 쓰는 API. 이미지 조회) · exception(공통 오류 처리) · response(공통 응답 규격) · security(JWT 인증) · storage(이미지 저장소 fake/S3) · mail(메일 발송 fake/SMTP)
├── user/            회원·인증 (김은혜)                      ...
├── subscription/    플랜·구독·결제·저장 카드 (김은혜). config(빌링키 암호화)·exception을 추가로 둠
├── character/       캐릭터·페르소나 조회 (관리자가 등록, 채팅이 읽음)   ... 캐릭터 사진(character_images) 엔티티·저장소는 배치가 안 써서 api에만 둠 (S15P31C109-359)
├── chat/            대화·메시지 저장·이력·FastAPI 연계 (오양호)
│   ├── controller/ChatController.java
│   ├── service/ChatService.java
│   ├── service/AiClient.java              FastAPI 호출
│   ├── repository/MessageRepository.java
│   ├── entity/Message.java
│   ├── dto/SendMessageRequest.java
│   └── dto/AiChatResponse.java
├── photocard/       포토카드 획득 판정 (오양호, S15P31C109-379). 대화 50회마다 뽑기 (아래 "포토카드")
├── event/           캐릭터 이벤트 메시지 (김은혜, S15P31C109-418). 엔티티·저장소는 common(api 관리자 API와 batch 발송이 같이 씀), 발송은 batch의 event 패키지 (아래 "캐릭터 이벤트 메시지")
├── voice/           AI 답변 음성 요청·상태·WAV 전달·FastAPI /tts 연계 (김은혜, S15P31C109-315). 메시지 음성(message_voices) 엔티티는 api에만 둠
└── admin/           관리자 API (오양호). 주소는 /admin/...로 시작 (아래 "관리자 API"). 엔티티·저장소는 각 기능 패키지 것을 쓰고 여기에는 controller·service·dto와 관리자 전용 조회 저장소(repository)만 둔다
```

각 기능 패키지 안은 아래 다섯 하위 패키지로 나누고, 처음엔 필요한 것만 만들고 파일이 생길 때 추가한다. 기능 전용 설정·예외가 필요하면 `config`·`exception`을 더 둔다 (`subscription/` 참고).

| 하위 패키지 | 두는 것 | 규칙 |
| --- | --- | --- |
| `controller` | `@RestController` | HTTP 요청을 받아 검증·변환만 하고 로직은 service에 위임 |
| `service` | `@Service` | 비즈니스 로직과 트랜잭션 경계. 외부 API 호출 클라이언트(예: FastAPI)도 여기 |
| `repository` | JPA `Repository` 인터페이스 | DB 접근 |
| `entity` | `@Entity` | DB 테이블과 1:1인 클래스 |
| `dto` | 요청·응답 record/class | 엔티티를 그대로 밖에 내보내지 않기 위한 것 |

## 오류 응답

오류는 `{"code", "message"}` 두 필드로 응답한다 (앱·FastAPI와 합의, S15P31C109-105). 기능 코드는 `throw new BusinessException(ErrorCode.X)`만 하고, 응답 변환은 `common/exception/GlobalExceptionHandler`가 맡는다. 새 오류는 `ErrorCode`에 대문자 스네이크 케이스로 한 줄 추가한다.

## 관리자 API

관리자(`members.role = 'ADMIN'`)만 부를 수 있는 API다 (권한 설정 S15P31C109-329).

**컨트롤러 규칙**: 주소를 `/admin/...`로 시작하면(context-path 포함 `/api/admin/...`) 따로 설정하지 않아도 관리자 전용이 된다. 컨트롤러에 권한 확인 코드를 넣지 않는다.

- `SecurityConfig`: 경로 `/admin/**`(`ADMIN_PATH_PATTERN`)는 토큰의 역할이 ADMIN이어야 통과한다.
- `common/security/AdminAccessInterceptor`(`WebMvcConfig`에서 같은 경로로 등록): 요청마다 DB의 회원 상태와 역할을 다시 확인한다 (`MemberAccessChecker.checkAdmin`). 토큰의 역할은 Access 만료(최대 30분)까지 남기 때문에, 권한을 회수하거나 탈퇴·이용 제한하면 바로 막히도록 DB를 본다.

| 상황 | 응답 |
| --- | --- |
| 토큰 없음·잘못됨 / 만료 | 401 `UNAUTHORIZED` / `ACCESS_TOKEN_EXPIRED` (다른 API와 같다) |
| 탈퇴한 관리자 | 401 `UNAUTHORIZED` |
| 이용 제한된 관리자 | 403 `MEMBER_SUSPENDED` |
| 관리자가 아님 (토큰 또는 DB의 역할이 MEMBER) | 403 `ADMIN_REQUIRED` |

관리자 토큰으로도 일반 회원 API(`/members/me` 등)는 지금처럼 쓸 수 있다.

**관리자 계정 만들기**: 가입 API로는 MEMBER만 생긴다. 로컬·서버 모두 앱(또는 가입 API)으로 가입한 뒤 DB에서 역할을 바꾼다. 비밀번호가 들어가는 시드 계정은 Flyway에 넣지 않는다.

```bash
# 로컬 (저장소 최상위 폴더). 서버는 서버 DB에 접속해 같은 SQL을 실행한다
docker compose -f ./infra/compose.local.yaml exec db psql -U peachtalk -d peachtalk -c "UPDATE members SET role = 'ADMIN' WHERE email = '관리자이메일@example.com'"
```

바꾼 뒤에는 **다시 로그인**해야 한다. 이미 받은 토큰에는 MEMBER가 남아 있어 관리자 API가 403이다. 권한을 회수할 때는 `role = 'MEMBER'`로 바꾸면 기존 토큰으로도 바로 막힌다.

**이메일 가림 규칙** (S15P31C109-366): 관리자 응답의 회원 이메일(`email`·`memberEmail`)은 원본을 주지 않고 `AdminEmailMask.mask`로 가려서 준다. 새 관리자 응답에 이메일을 넣을 때도 반드시 이 메서드를 거친다.

- `ssafy@ssafy.com` → `s****y@s****y.com`. @ 앞부분과 도메인 이름(첫 번째 점 앞)을 각각 첫 글자·끝 글자만 남기고, 그 뒤(`.com`, `.co.kr`)는 그대로 둔다. 별표는 글자 수와 상관없이 4개다.
- 짧으면 더 가린다: 2글자는 첫 글자만(`ab` → `a****`), 1글자는 전부(`a` → `****`).
- 화면이 아니라 서버에서 가린다(화면에서만 가리면 응답에 원본이 남는다). 회원 목록의 이메일 검색은 서버가 원본으로 찾으므로 그대로 된다. 앱이 쓰는 API는 바꾸지 않았다.
- 대상: 회원 목록·상세, 구독 현황, 결제 내역, 선제발화 계획·발송 내역.

**만든 API** (화면은 `admin-web/`. 응답 ID는 숫자다. 앱용 API처럼 문자열로 바꾸지 않는다)

| API | 설명 |
| --- | --- |
| `GET /api/admin/characters` | 캐릭터 목록. 긴 본문(상세 소개·페르소나)은 빼고 음성 ID·페르소나 버전·선제발화 간격을 준다 (339) |
| `GET /api/admin/characters/{id}` | 캐릭터 상세. 앱용 조회와 달리 페르소나·음성 ID·선제발화 간격까지 준다 |
| `PATCH /api/admin/characters/{id}` | 캐릭터 수정. 아래 규칙 |
| `POST /api/admin/characters` | 캐릭터 신규 등록 (357). 201과 캐릭터 상세. 아래 규칙 |
| `POST /api/admin/characters/{id}/images` | 캐릭터 사진 올리기 (360). multipart `image`(PNG·JPEG, 5MB 이하) + `type`(`GALLERY`·`BACKGROUND`). 한 장씩, 바로 반영. 201과 그 사진 `{ id, type, imageUrl, sortOrder }`. 아래 규칙 |
| `PUT /api/admin/characters/{id}/images` | 캐릭터 사진 정리 (360). `{ galleryImageIds, backgroundImageId }`로 갤러리 순서·삭제와 배경 삭제를 한 번에. 200과 `{ galleryImages, backgroundImage }`. 아래 규칙 |
| `GET /api/admin/character-groups` | 캐릭터 그룹 목록 (357). 등록 화면에서 소속 그룹을 고르는 데 쓴다. `{ id, code, name, context }` |
| `POST /api/admin/character-groups` | 캐릭터 그룹 등록. `{ code, name, context }` 모두 필수. 201 |
| `GET /api/admin/members` | 회원 목록 (340). `keyword`(이메일·닉네임에 들어 있는 글자)·`status`·`page`(0부터)·`size`(1~100, 기본 20). 최근 가입 순. 응답 `{ items, page, size, totalElements }` |
| `GET /api/admin/members/{id}` | 회원 상세. 프로필·상태·현재 플랜·알림 설정·탈퇴 정보. 비밀번호 해시는 주지 않는다 |
| `PATCH /api/admin/members/{id}/status` | 이용 제한·해제. `{ "status": "SUSPENDED" \| "ACTIVE" }`. 아래 규칙 |
| `GET /api/admin/members/{id}/conversations` | 회원의 대화방 목록 (341). 캐릭터·메시지 수·마지막 대화 시각. 최근에 대화한 방이 먼저 |
| `GET /api/admin/conversations/{id}/messages` | 대화방의 메시지. `page`(0부터, 0이 가장 최근)·`size`(1~100, 기본 50). 최신 메시지가 먼저. 응답 `{ conversation, items, page, size, totalElements }` |
| `GET /api/admin/subscriptions` | 유료 구독 계약 목록 (342). `status`(없으면 이용 중인 계약만: `ACTIVE` + `CANCEL_SCHEDULED`. `ENDED`로 끝난 계약도 조회)·`page`·`size`(1~100, 기본 20). 최근 시작 순. 응답 `{ items, page, size, totalElements }` |
| `GET /api/admin/payments` | 결제 목록. `status`(없으면 모든 상태: `READY`·`APPROVED`·`FAILED`·`CANCELED`)·`refundStatus`(선택, `REQUESTED`·`DONE`·`FAILED`. 387)·`page`·`size`. 최근 생성 순. 실패·취소 이유(`failureCode`·`failureMessage`)와 즉시 해지 환불(`refund`, 없으면 null) 포함 |
| `GET /api/admin/dashboard` | 서비스 이용 현황 숫자 (343). 회원·구독·매출·오늘 대화·캐릭터별·선제발화·음성. 아래 규칙 |
| `GET /api/admin/proactive-plans` | 선제발화 계획·발송 내역 (362). `status`(없으면 보낼 예정 `PLANNED`. `SENT`·`SKIPPED`·`CANCELED`)·`page`·`size`(1~100, 기본 20). 아래 규칙 |

캐릭터 수정 규칙 (`AdminCharacterService`, 테스트 `AdminCharacterApiTest`)

- **보낸 값만 바꾼다** (JSON에 없거나 null이면 그대로). 고칠 수 있는 값: `name`·`nameEn`·`shortBio`·`bio`·`initialMessage`·`channelPreviewText`·`themeColor`·`avatarBgColor`·`personaProfile`·`voiceId`·`proactiveMinHours`·`proactiveMaxHours`. `code`·그룹·프로필 이미지는 고치지 않는다.
- `channelPreviewText`·`voiceId`는 **빈 문자열을 보내면 지운다**(NULL). 나머지 글자 값은 빈 문자열·공백만 보내면 400 `VALIDATION_FAILED`.
- `personaProfile`의 **내용이 실제로 바뀔 때만** `persona_version`을 1 올린다. 수정 화면이 폼 전체를 보내 같은 본문이 다시 와도 버전은 그대로다.
- 선제발화 간격은 1시간 이상, 최대 ≥ 최소. 하나만 보내도 저장된 나머지 값과 합쳐 확인한다 (어기면 400).
- 바뀐 값은 다음 요청부터 쓰인다: 앱 조회, 대화 요청의 페르소나(요청마다 DB에서 읽음), 배치 스캔의 N~M. `initialMessage`는 새로 만들어지는 대화방부터 적용된다.
- 두 관리자가 같은 캐릭터를 동시에 고치면 나중에 저장한 값이 남는다 (충돌 확인 없음).

캐릭터·그룹 등록 규칙 (`AdminCharacterService`, 테스트 `AdminCharacterCreateApiTest`)

- 캐릭터 필수 값: `groupId`·`code`·`name`·`nameEn`·`shortBio`·`bio`·`initialMessage`·`themeColor`·`avatarBgColor`·`personaProfile`. 선택 값: `channelPreviewText`·`voiceId`(없거나 빈 문자열이면 NULL), `proactiveMinHours`·`proactiveMaxHours`(없으면 2·6시간). 길이·형식 제한은 수정과 같다.
- `code`(캐릭터·그룹 모두)는 영문 소문자·숫자와 단어 사이 하이픈만 쓴다 (`lumi`, `star-light`). 이미 있는 코드면 409 `CODE_ALREADY_EXISTS`(무엇의 코드인지는 `message`). `code`와 소속 그룹은 등록 뒤 바꿀 수 없다.
- 없는 `groupId`면 400 `VALIDATION_FAILED`. 다른 IP의 캐릭터는 그 IP의 그룹을 먼저 만들어 넣는다 (그룹 배경 `context`가 대화 요청마다 페르소나 앞에 붙으므로, 기존 그룹에 넣으면 배경이 섞인다). 솔로 캐릭터도 한 명짜리 그룹으로 만든다.
- **등록하면 바로 노출된다**: 앱 캐릭터 목록(`GET /api/characters`)에 나오고 대화방을 열 수 있다. `persona_version`은 1에서 시작한다. 숨김(공개 전 준비 상태)·삭제는 없다. 잘못 등록하면 수정으로 고치거나 DB에서 직접 지운다.
- 사진은 여기서 받지 않는다. 등록한 뒤 아래 사진 API로 올린다. 사진을 올리기 전까지 새 캐릭터는 사진 없이(`profileImageUrl` null) 나온다.
- 그룹 수정·삭제 API는 없다. 캐릭터 응답에는 `groupName`(목록·상세)과 `groupId`(상세)가 들어간다.

캐릭터 사진 규칙 (`AdminCharacterImageService`, 테스트 `AdminCharacterImageApiTest`, S15P31C109-360)

- 캐릭터 상세(`GET`·`PATCH`·`POST /api/admin/characters...`) 응답에 `galleryImages`(순서대로)·`backgroundImage`(없으면 null)·`profileImageUrl`(= 갤러리 1순위, 없으면 null)이 들어간다. 사진 하나는 `{ id, type, imageUrl, sortOrder }`이고 `imageUrl`은 앱과 같은 이미지 조회 주소다.
- **올리기**는 한 장씩 바로 저장된다 (폼의 저장 버튼과 상관없음).
  - `GALLERY`: 맨 뒤에 붙는다(지금 마지막 순서 + 1). 캐릭터당 최대 `peachtalk.character-image.gallery-max-count`(기본 10)장. 넘으면 409 `CHARACTER_IMAGE_LIMIT_EXCEEDED`. 장수 확인에 잠금은 없어 두 관리자가 동시에 올리면 한 장 넘을 수 있다.
  - `BACKGROUND`: 캐릭터당 1장. 이미 있으면 같은 행의 키만 새 사진으로 바꾼다(교체). 예전 파일은 커밋 뒤 지운다.
  - 오류: 파일 없음·`type`이 다름 400 `VALIDATION_FAILED`, 5MB 초과 413 `FILE_TOO_LARGE`, PNG·JPEG가 아님 422 `INVALID_FILE_TYPE`, 없는 캐릭터 404 `NOT_FOUND`, S3 업로드 실패 503 `SERVICE_UNAVAILABLE`.
- **정리**는 수정 화면의 "사진 저장"이 남길 상태 전체를 보낸다.
  - `galleryImageIds`(필수, 빈 배열 가능): 보낸 순서대로 `sort_order`를 0부터 다시 매긴다. 목록에 없는 갤러리 사진은 지운다.
  - `backgroundImageId`: 지금 배경 ID면 그대로, null이면 배경을 지운다.
  - 중복 ID, 이 캐릭터의 갤러리가 아닌 ID, 이 캐릭터의 배경이 아닌 ID는 400 `VALIDATION_FAILED` (이유는 `message`). 새 사진은 정리로 넣을 수 없고 올리기로만 넣는다.
- 파일은 DB가 커밋된 뒤 지운다 (`TransactionSynchronization`). 롤백되면 이번에 올린 새 파일만 지우고 예전 파일은 그대로 둔다. S3 삭제가 실패하면 로그만 남긴다 (DB에서 키가 빠져 조회 API는 404).
- 바뀐 사진은 앱이 캐릭터 목록·상세를 다시 받을 때 보인다. 앱은 목록 화면에 돌아올 때·앱이 다시 앞으로 올 때 목록을, 프로필·채널 화면을 열 때 상세를 다시 받는다.

회원 이용 제한 규칙 (`AdminMemberService`, 테스트 `AdminMemberApiTest`)

- 관리자가 고를 수 있는 상태는 `ACTIVE`(해제)·`SUSPENDED`(이용 제한)뿐이다. `WITHDRAWN`을 보내면 400 `VALIDATION_FAILED` (탈퇴는 회원 본인만 한다).
- 탈퇴한 회원은 상태를 바꿀 수 없고, 관리자 계정(자기 자신 포함)은 이용 제한할 수 없다 → 409 `MEMBER_STATUS_NOT_CHANGEABLE` (이유는 `message`). 관리자를 제한하려면 먼저 `role`을 `MEMBER`로 되돌린다.
- 이미 그 상태면 그대로 200이다.
- 제한의 효과는 새로 만들지 않고 기존 장치가 맡는다: 로그인 차단(`AuthService`), 받아 둔 Access Token은 기능마다 403 `MEMBER_SUSPENDED`(`MemberAccessChecker`), 재발급 때 Refresh Token 삭제, 선제발화 스캔·자동 결제 대상 제외. 그래서 제한하면 다음 요청부터 바로 막힌다.
- 제한 사유·제한한 관리자·시각은 저장하지 않는다 (`members`에 그런 컬럼이 없다). 제한 전에 이미 잡혀 있던 선제발화 계획(PLANNED)은 취소하지 않아 한 번은 나갈 수 있다.
- 회원 목록 검색은 `admin/repository/AdminMemberSearchRepository`(조건을 코드로 조립하는 Specification). 검색어의 `%`·`_`는 글자 그대로 찾는다. 회원 기능의 `MemberRepository`는 건드리지 않았다.

선제발화 계획 조회 규칙 (`AdminProactivePlanService`, 테스트 `AdminProactivePlanApiTest`)

- **읽기 전용**이다. 계획을 만들고 상태를 바꾸는 것은 배치 서버뿐이다. 계획 취소·즉시 발송 API는 없다.
- 정렬: `PLANNED`는 보낼 시각(`sendAt`)이 빠른 순, 나머지는 최근 순.
- 계획마다 회원(이메일·닉네임)·캐릭터·이유(`triggerType`: `IDLE` 대화 끊김 / `SCHEDULE` 일정)를 붙여 준다. `SENT`면 실제 보낸 시각(`sentAt` = 저장된 메시지의 시각)·메시지 앞 100자(`messagePreview`)·답장 여부(`replied`)도 준다.
- 건너뜀·취소의 이유는 내보내지 못한다 (`proactive_plans`에 이유 컬럼이 없다). 일정 기반 계획은 보낼 시각 2시간 전에야 생기므로 그보다 먼 예정은 목록에 없다.
- 테이블 5개를 붙여 읽어서 `admin/repository/AdminProactivePlanQuery`가 SQL을 직접 쓴다 (대시보드와 같은 방식).

대화 조회 규칙 (`AdminConversationService`, 테스트 `AdminConversationApiTest`)

- **읽기 전용**이다. GET만 있고 메시지 수정·삭제 API는 만들지 않았다. 관리자가 읽어도 회원의 읽은 위치(`last_read_message_id`)는 바뀌지 않는다.
- 앱 응답과 달리 **차단된 메시지(`status = BLOCKED`)도 본문과 함께** 내보낸다. 메시지 수에도 포함한다.
- 메시지마다 `emotion`(캐릭터 답변의 표정)과 `proactive`(선제발화로 보낸 메시지인지. `proactive_plans.sent_message_id`로 판단)를 준다.
- `public` 스키마의 대화 원문만 본다. 장기기억(`ai` 스키마)은 읽지 않는다.
- 채팅 기능의 `MessageRepository`는 "차단 메시지 제외·커서 방식"이라 관리자 화면(전부 보기·쪽 번호)과 맞지 않아 `admin/repository/AdminConversationQueryRepository`를 따로 뒀다. 대화방별 메시지 수·마지막 시각은 대화방마다 따로 세지 않고 한 번에 센다.

구독·결제 현황 규칙 (`AdminSubscriptionService`, 테스트 `AdminSubscriptionApiTest`)

- **읽기 전용**이다. GET만 있고 환불·해지·플랜 변경 API는 만들지 않았다. 즉시 해지 환불은 회원이 해지할 때 생기고(SUB-6), 관리자는 그 결과만 본다.
- "유료 구독" 한 건 = 자동 갱신 계약(`auto_renewals`) 한 행이다. `currentPeriodEnd`는 다음 결제 시각(해지 예약이면 이용이 끝나는 시각), `endType`은 끝난 이유다 (`EXPIRED` 해지 후 기간 만료·`PAYMENT_FAILED` 갱신 결제 실패·`WITHDRAWN` 탈퇴·`TERMINATED` 즉시 해지).
- 결제는 승인된 것만이 아니라 주문만 만든 것(`READY`)·실패·취소까지 보여 준다 (앱의 내 결제 내역은 승인된 결제만).
- 결제마다 즉시 해지 환불(`refund`)을 붙인다 (387). `{ status, amount, failureCode, failureMessage, requestedAt, completedAt }`, 없으면 null. 결제 하나에 환불은 최대 하나다.
  - 부분 취소라 환불해도 결제의 `status`는 `APPROVED`, `amount`는 원래 결제 금액 그대로다.
  - `FAILED`는 자동으로 다시 하지 않으므로 관리자가 직접 확인한다. `failureCode`가 `REFUND_UNCONFIRMED`면 토스가 거절한 게 아니라 14일 동안 결과를 확인하지 못한 것이라, 실제로는 환불됐을 수 있어 토스에서 먼저 확인한다. 그 밖의 코드는 토스가 거절한 코드다.
  - `refundStatus`를 주면 환불이 그 상태인 결제만 나온다 (`status`와 함께 주면 둘 다 맞는 결제). 관리자 웹의 "환불 실패만" 필터가 쓴다.
- **빌링키와 그 ID, PG 거래 키(`providerPaymentKey`), 카드 정보(카드사·가린 번호), 환불의 토스 멱등키·거래 키는 응답에 넣지 않는다.**
- 회원 이메일·닉네임과 환불은 그 쪽에 나온 것을 한 번에 읽어 붙인다 (행마다 따로 읽지 않는다).
- 구독·결제 기능의 저장소는 건드리지 않고 `admin/repository/AdminSubscriptionQueryRepository`·`AdminPaymentQueryRepository`·`AdminPaymentRefundQueryRepository`를 따로 뒀다.

대시보드 집계 규칙 (`AdminDashboardService`·`AdminDashboardQuery`, 테스트 `AdminDashboardApiTest`)

- **요청이 올 때마다 DB에서 바로 센다.** 통계 테이블·집계 배치는 없다 (아키텍처 v10). 조회 9번으로 끝나고 저장하는 것은 없다.
- "오늘"·"이번 달"·"최근 7일"은 **한국 시간** 기준이다 (`ClockConfig.KST`). 최근 7일은 오늘을 포함한 7일이다.

| 묶음 | 값 | 세는 기준 |
| --- | --- | --- |
| `members` | `total`·`active`·`suspended`·`withdrawn`·`joinedToday` | `total`은 탈퇴를 뺀 회원. `joinedToday`는 오늘 가입한 회원(지금 상태와 상관없이) |
| `subscriptions.plans` | 플랜별 이용 회원 수 | 유료 = 살아 있는 자동 갱신 계약 수(자동 갱신 중 + 해지 예약, 구독 목록의 "이용 중"과 같은 기준). 무료 = 탈퇴하지 않은 회원 − 유료. 플랜 목록은 `plans` 테이블에서 읽는다 |
| `subscriptions.revenueThisMonth` | 이번 달 매출 (환불 차감) | 이번 달에 승인된(`APPROVED`) 결제의 금액 합계 − `refundedThisMonth` (387). 환불은 완료된 달에서 빼므로 지난달 결제를 이번 달에 많이 환불하면 음수가 될 수 있다 |
| `subscriptions.refundedThisMonth` | 이번 달 환불 금액 | 이번 달에 완료된(`DONE`, `completed_at` 기준) 즉시 해지 환불의 금액 합계. 처리 중·실패는 돈이 나가지 않았으므로 넣지 않는다. V21의 부분 인덱스 `ix_payment_refunds_completed`를 쓴다 |
| `chat` | 오늘 회원 메시지·캐릭터 답변·차단된 메시지·대화한 회원 수 | 오늘 만들어진 메시지. 회원 메시지 수에는 차단된 것도 포함 |
| `characters` | 캐릭터마다 대화방 수·최근 7일 메시지 수 | 대화가 없는 캐릭터도 0으로 나온다 |
| `proactive` | 최근 7일 보냄·답장 받음·건너뜀·취소, `replyRate` | 보낼 차례(`send_at`)가 최근 7일인 계획. `replyRate` = 답장 받은 수 ÷ 보낸 수, 보낸 게 없으면 null |
| `voice.ttsToday` | 오늘 음성 듣기 횟수 | `daily_usages`의 오늘 `TTS` 합계 (실패해 돌려준 횟수는 빠진 값) |

- 여러 테이블을 세는 일이라 JPA 대신 SQL을 직접 쓴다 (`NamedParameterJdbcTemplate`). 한 테이블을 조건별로 셀 때는 `count(*) FILTER (WHERE ...)`로 한 번만 읽는다.
- 한계: `messages.created_at`에 인덱스가 없어 메시지가 많아지면 "오늘 메시지"·"최근 7일 메시지" 집계가 느려진다. 그때는 인덱스를 추가하거나 배치가 날짜별로 집계해 둔 테이블로 바꾼다. 날짜별 추이·기간 선택은 없다.

## 포토카드

회원이 한 캐릭터와 대화를 50번 할 때마다 그 캐릭터의 포토카드 1장을 얻는다 (에픽 S15P31C109-378). 획득 판정(379), 사진첩 조회(380), 관리자 등록·등급 지정·확률 설정(381)이 있다.

**테이블** (V22)

| 테이블 | 내용 |
| --- | --- |
| `photocard_grades` | 등급. `code`(LEGENDARY·RARE·COMMON), `name`(전설·희귀·일반), `rank`(1이 가장 높음). 코드에 고정하지 않고 여기서 관리한다 |
| `photocards` | 포토카드. 캐릭터·등급·이미지 키(비공개 S3, 키만 저장) |
| `photocard_grade_rates` | 캐릭터별 등급 확률(%). 행이 없는 캐릭터는 지급하지 않는다 |
| `member_photocards` | 회원이 얻은 카드. `(member_id, photocard_id)` 고유라 같은 카드는 한 번만 |
| `photocard_progress` | 회원·캐릭터별 대화 횟수 |

**획득 규칙**

- 횟수: 정상 답변을 받은 메시지만 1회로 센다 (`ChatService`가 AI 답변을 저장한 뒤 `PhotocardDrawService.countAndDraw`를 부른다). 차단·시간 초과·오류는 세지 않고, 같은 요청을 다시 보낸 재시도도 두 번 세지 않는다. 하루 대화 한도를 세는 기준과 같다. V22를 적용한 뒤의 대화부터 센다(이전 대화는 세지 않는다).
- 횟수가 50의 배수가 되는 순간에 한 번 뽑는다. 그때 줄 카드가 없으면(전부 모음, 확률 미설정) 그 차례는 그냥 지나간다.
- 뽑기 (`PhotocardDrawRule`, 순수 계산): ① 캐릭터의 등급 확률로 등급을 정한다 → ② 그 등급에서 회원이 아직 없는 카드 중 하나를 같은 확률로 고른다.
- 뽑힌 등급의 카드를 다 모았으면 아래 등급(가까운 것부터), 없으면 위 등급에서 찾는다.
- 확률이 0%인 등급은 꺼 둔 것으로 본다. 직접 뽑히지 않고, 다른 등급 대신 주지도 않는다.
- 확률 합이 100이 아니어도 비율대로 뽑는다. 합이 100인지는 관리자 API(381)가 저장할 때 확인한다.
- 포토카드 판정이 실패해도 대화 응답은 그대로 보낸다(실패는 로그). 횟수 올리기와 지급은 한 트랜잭션이라, 지급이 실패하면 횟수도 되돌아간다.

**사진첩 조회** (S15P31C109-380)

- `GET /api/photocards/me`: 로그인한 회원이 얻은 카드를 최근에 얻은 순서로 준다. `?characterId=3`을 붙이면 그 캐릭터의 카드만 준다. 응답은 배열이고 한 장은 `{ id, characterId, gradeCode, gradeName, imageUrl, acquiredAt }`이다 (`id`·`characterId`는 문자열).
- 이미지: `imageUrl`은 이미지 조회 API(`GET /api/images/photocards/...`) 주소다. `PhotocardImageAccessPolicy`가 그 카드를 얻은 회원에게만 열어 주고, 얻지 못한 카드·없는 카드는 404다. 키는 `photocards/`로 시작해야 한다(서버의 Spring에는 `photocards/*` 권한이 필요하다).
- 메시지 전송 응답(`POST /api/chats/{characterId}/messages`)에 `acquiredPhotocard`가 추가됐다. 이번 답변으로 카드를 얻었으면 위와 같은 한 장, 아니면 `null`이다. 이미 답변이 끝난 재시도에는 다시 담지 않는다.
- 관리자는 등록된 포토카드 이미지를 모두 볼 수 있다(381). 역할은 토큰이 아니라 DB에서 다시 읽고, 지워진 카드는 관리자도 볼 수 없다.

**관리자 포토카드 관리** (S15P31C109-381. 코드는 `admin` 패키지, 화면은 관리자 웹 캐릭터 수정 화면의 "포토카드" 서랍)

| API | 설명 |
| --- | --- |
| `GET /api/admin/characters/{id}/photocards` | 캐릭터의 포토카드(`photocards`: 높은 등급 먼저, 얻은 회원 수 `ownerCount` 포함)와 등급 확률(`gradeRates`: 모든 등급, 정하지 않았으면 `ratePercent`가 null, 등급별 카드 수 `cardCount`) |
| `POST /api/admin/characters/{id}/photocards` | 포토카드 등록. multipart `image`(jpg·png 5MB 이하) + `gradeCode`. 201. 이미지는 `photocards/{캐릭터ID}/{UUID}.{png\|jpg}` 키로 저장한다 |
| `PUT /api/admin/characters/{id}/photocard-rates` | 등급 확률 저장. `{ rates: [{ gradeCode, ratePercent }] }`. 모든 등급을 한 번씩, 각각 0~100(소수 둘째 자리까지), 합이 정확히 100이어야 한다. 아니면 400 `VALIDATION_FAILED` |
| `PATCH /api/admin/photocards/{photocardId}` | 등급 변경. `{ gradeCode }`. 이미 얻은 회원의 사진첩에도 바뀐 등급으로 보인다 |
| `DELETE /api/admin/photocards/{photocardId}` | 삭제. 204. 한 명이라도 얻은 카드는 409 `PHOTOCARD_ALREADY_OWNED` (회원 사진첩에서 사라지지 않게) |

- 등록·등급 변경·확률 저장은 바로 반영된다. 다음 50번째 대화의 뽑기부터 쓰인다.
- 확률을 한 번도 저장하지 않은 캐릭터는 카드가 지급되지 않는다. 0%로 둔 등급은 뽑히지 않는다.
- 파일 정리는 캐릭터 사진과 같다: 등록이 롤백되면 방금 올린 파일을 지우고, 삭제는 DB 커밋 뒤에 파일을 지운다.
- 서버의 Spring에는 S3 `photocards/*` 권한(올리기·읽기·지우기)이 필요하다.

## 캐릭터 이벤트 메시지

관리자가 캐릭터별로 등록한 메시지(음원·뮤직비디오 발매 공지 등)를 정한 시각에 그 캐릭터와 대화방이 있는 활성 회원의 대화방에 캐릭터 메시지로 넣고 푸시한다 (S15P31C109-418, 설계 [docs/character-event-message.md](docs/character-event-message.md)). 문구는 관리자가 쓴 그대로이고 `{닉네임}`만 회원 닉네임으로 바꾼다. FastAPI는 부르지 않는다.

| 테이블 (V24) | 내용 |
| --- | --- |
| `character_events` | 이벤트. 제목(관리용)·본문(≤1000자)·링크(`https://`만, 주소와 버튼 문구가 함께)·보낼 시각·상태(`SCHEDULED`·`SENDING`·`DONE`·`CANCELED`) |
| `character_event_deliveries` | 회원별 발송 기록. 상태(`PENDING`·`SENT`·`FAILED`)·잠금 실패 횟수·저장한 메시지. 한 이벤트를 한 회원에게 한 번만(고유 제약) |
| `messages.character_event_id` | 이벤트로 보낸 메시지 표시. 앱 메시지 응답의 `event`(`{ link: { url, label } \| null }`, 일반 메시지는 null), 관리자 대화 조회의 `event`에 쓴다 |

**관리자 API** (코드는 `admin` 패키지)

| API | 설명 |
| --- | --- |
| `GET /api/admin/characters/{id}/events` | 이벤트 목록(보낼 시각 최신순). 이벤트마다 `delivery: { total, sent, pending, failed }` |
| `POST /api/admin/characters/{id}/events` | 등록 `{ title, body, linkUrl?, linkLabel?, sendAt }`. 201. 보낼 시각은 지금 이후. 숨긴 캐릭터면 409 `CHARACTER_HIDDEN` |
| `PATCH /api/admin/events/{eventId}` | 보낸 값만 수정(링크는 빈 문자열이면 지움). `SCHEDULED`일 때만, 아니면 409 `CHARACTER_EVENT_NOT_CHANGEABLE` |
| `POST /api/admin/events/{eventId}/cancel` | 취소. `SCHEDULED`일 때만. 보내기 시작한 뒤에는 멈출 수 없다 |

- 수정·취소와 배치의 펼치기는 이벤트 행을 잠그고(`SELECT … FOR UPDATE`) 상태를 본다. 둘이 겹쳐도 한쪽이 끝난 상태를 본다.
- 받는 사람: 펼치는 순간 그 캐릭터와 대화방이 있는 `ACTIVE` 회원. 선제발화 수신 설정과 관계없이 받고, 푸시 수신을 끈 회원은 메시지만 저장한다. 펼친 뒤 탈퇴·이용 제한된 회원과 숨긴 캐릭터는 보내지 않는다(FAILED).
- 보낼 때 그 대화방의 PLANNED IDLE 선제발화는 취소한다(일정 기반은 그대로). 하루 1건 제한에는 세지 않는다.
- 사용자가 이벤트 메시지를 넣는 중인 대화방에 메시지를 보내면 선제발화와 같은 409 `CHAT_PROACTIVE_IN_PROGRESS`.
- 공지 메시지는 음성으로 만들지 않는다: 음성 요청은 400 `VOICE_NOT_SUPPORTED`(플랜·한도 확인 전). 앱은 공지 표시를 붙이고 음성 버튼을 숨긴다.
- 서버 배포 전 V24 승인이 필요하다(테이블 생성·FK는 배포 게이트의 자동 승인 범위 밖).

## 비밀번호 재설정

비밀번호를 잊은 회원이 로그인 없이 메일로 받은 6자리 인증 코드로 비밀번호를 바꾼다 (S15P31C109-112). 두 API 모두 `SecurityConfig`의 공개 주소다.

1. `POST /api/auth/password-reset/request` `{ email }` → 항상 204. 정상 회원에게만 코드 메일을 보낸다
2. `POST /api/auth/password-reset/confirm` `{ email, code, newPassword }` → 204. 토큰은 주지 않는다 (앱은 로그인 화면으로)

- 코드는 Redis에만 둔다 (`user/service/PasswordResetCodeService`). DB 테이블은 없다
  - 10분 유효, 한 번 쓰면 사라짐, 새로 받으면 이전 코드는 못 씀, 5번 틀리면 맞는 코드도 거부
  - 키에는 이메일 해시, 값에는 코드 해시만 넣는다 (메일 주소·코드 원문을 저장하지 않음)
- 같은 이메일로 60초에 한 번, 하루(한국 시간) 5번까지 요청할 수 있다. 가입 여부와 상관없이 똑같이 센다
- 가입되지 않은 이메일, 탈퇴·이용 제한 회원도 요청 응답은 같다 (204, 메일만 안 감). 계정이 있는지 드러나지 않게
- 메일은 응답 뒤 전용 스레드(`PasswordResetMailSender`)에서 보낸다. 보내지 못해도 응답은 바뀌지 않고 서버 로그에 `memberId`로 남는다
- 재설정하면 그 회원의 모든 기기 Refresh Token을 지운다 (다른 기기도 다시 로그인). 이미 받은 Access Token은 만료(최대 30분)까지 남는다
- 유효시간·횟수는 `application.properties`의 `peachtalk.password-reset.*`로 바꾼다

| 상황 | 응답 |
| --- | --- |
| 이메일·코드·비밀번호 형식 오류 | 400 `VALIDATION_FAILED` (코드는 소모되지 않음) |
| 코드가 틀림·만료·이미 씀·5번 틀림, 가입되지 않은 이메일 | 400 `INVALID_RESET_CODE` |
| 같은 이메일로 너무 자주 요청 | 429 `PASSWORD_RESET_TOO_MANY_REQUESTS` |
| Redis 장애 | 503 `SERVICE_UNAVAILABLE` |

**메일 발송**: `common/mail/EmailSender`를 쓰고, 실제 수단은 `MAIL_CLIENT`로 고른다.

| `MAIL_CLIENT` | 동작 |
| --- | --- |
| `fake` (기본) | 보내지 않고 서버 로그에 본문(인증 코드)을 남긴다. 로컬 개발·테스트용 |
| `smtp` | `MAIL_HOST`·`MAIL_PORT`(기본 Gmail `smtp.gmail.com:587`)로 실제 발송. `MAIL_USERNAME`·`MAIL_PASSWORD`·`MAIL_FROM`이 비어 있으면 앱이 시작하지 않는다 |

Gmail은 구글 계정에 2단계 인증을 켜고 [앱 비밀번호](https://myaccount.google.com/apppasswords)(16자리, 공백 없이)를 `MAIL_PASSWORD`에 넣는다. `MAIL_USERNAME`·`MAIL_FROM`은 그 Gmail 주소로 똑같이 둔다. 서버에서는 반드시 `smtp`로 둔다 (`fake`면 메일이 안 가고 코드가 서버 로그에 남는다).

- 로컬 `api/.env`를 `smtp`로 두면 `./mvnw test`도 진짜 메일을 보내려 한다. 테스트할 때는 `MAIL_CLIENT=fake ./mvnw test`처럼 덮어쓴다
- 일부 학교·회사 메일 서버는 Gmail에서 보낸 자동 메일을 받지 않거나 스팸으로 보낸다 (jbnu.ac.kr 미수신 확인, gmail.com은 수신 확인)
- 다른 발송 수단(SES 등)은 `EmailSender` 구현체를 추가하고 `MAIL_CLIENT` 값을 하나 늘리면 된다

## 이미지 저장소

S3 버킷은 비공개다. DB에는 키(예: `members/1/profile-ab12cd34.png`)만 저장하고, 앱에 내보내는 주소는 `STORAGE_BASE_URL` + 키 = 이미지 조회 API `GET /api/images/{키}`다 (S15P31C109-207). 앱은 이 주소를 로그인 토큰과 함께 불러야 이미지를 받는다.

- 조회 API(`common/controller/ImageController`)는 키 앞부분을 보고 맞는 `ImageAccessPolicy`에 볼 권한을 묻는다. 맞는 규칙이 없거나 권한이 없으면 404다 (남의 이미지가 있는지도 알려 주지 않음).
- 지금 규칙은 두 개다. 다른 비공개 이미지를 추가할 때는 Spring에 그 경로의 S3 권한을 받고, `ImageAccessPolicy` 구현체를 하나 만들고, DB에 키를 저장하면 된다.
  - `members/`: 본인의 지금 프로필·배경만 (`user/service/MemberImageAccessPolicy`)
  - `characters/{캐릭터ID}/gallery/`·`characters/{캐릭터ID}/background/`: 로그인한 이용 가능 회원 누구나. 단, 지금 `character_images`에 있는 키만 (지운 사진·교체 전 배경은 404) (`character/service/CharacterImageAccessPolicy`, S15P31C109-359). 포토카드처럼 회원마다 볼 수 있는 사진이 다른 종류는 경로를 따로 두고 규칙을 하나 더 만든다
- 캐릭터 사진 (S15P31C109-359): `character_images`(V19)에 `image_type`이 `GALLERY`(상세 화면 갤러리, `sort_order` 순서, 같으면 `id` 순)와 `BACKGROUND`(프로필 화면 배경, 캐릭터당 1장)로 저장한다. 캐릭터 목록·상세 응답(`CharacterService`)에 같은 값으로 `galleryImages: [{ id, imageUrl, sortOrder }]`·`backgroundImageUrl`·`profileImageUrl`(= 갤러리 1순위 사진, `characters.profile_image_url` 칸은 안 씀)을 넣는다. 앱이 목록 데이터로 상세·프로필 화면을 먼저 그리기 때문에 목록에도 넣고, 목록은 모든 캐릭터의 사진을 쿼리 한 번으로 읽는다. 사진 올리기·삭제·순서 변경은 관리자 API(위 "캐릭터 사진 규칙", S15P31C109-360)로 하고, 키는 `characters/{캐릭터ID}/gallery|background/{UUID}.{png|jpg}`다. 서버의 Spring에는 `characters/*` 권한이 필요하다
- 키는 이미지를 바꿀 때마다 새로 만들어 내용이 바뀌지 않으므로 응답은 `Cache-Control: private, max-age=31536000, immutable`이다.
- AI 답변 음성 WAV(`chat-audio/{characterId}/{messageId}.wav`)도 같은 저장소(`ImageStorage`)에 있다. FastAPI가 저장하고, Spring은 이미지 조회 API가 아니라 음성 API(`GET /api/chats/{characterId}/messages/{messageId}/voice/audio`, `voice/`)로 읽어 전달한다 (S15P31C109-315). 서버의 Spring에는 `chat-audio/*` 읽기 권한이 필요하다.

## 환경변수

이름과 설명은 [api/.env.example](api/.env.example)에 있다 (`api/.env`로 복사). 로컬(`local` 프로필)은 복사만 해도 뜨지만, 서버 프로필에서는 **`JWT_PRIVATE_KEY`·`JWT_PUBLIC_KEY`·`BILLING_KEY_SECRET`이 비어 있으면 앱이 시작하지 않는다.** 실제 FastAPI와 연결하려면 `AI_CLIENT=fastapi`(음성 합성은 `AI_TTS_CLIENT=fastapi`도), 토스 결제는 `PAYMENT_GATEWAY=toss`와 `TOSS_SECRET_KEY`가 필요하다. 비밀번호 재설정 메일을 실제로 보내려면 `MAIL_CLIENT=smtp`와 `MAIL_USERNAME`·`MAIL_PASSWORD`·`MAIL_FROM`이 필요하다 (위 "비밀번호 재설정").
