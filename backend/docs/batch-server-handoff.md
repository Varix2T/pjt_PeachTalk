# 배치 서버 서버 실행 인수 자료 (인프라 전달용)

- 받는 사람: 인프라 김채원 (Jira S15P31C109-152 "Batch 코드·실행·예약 조건 인수", 이어서 173·174)
- 작성: BE 오양호, 2026-11-10 (S15P31C109-330). 기준 커밋: `dev` a58eeaa (277~280·321 병합 뒤. 이후 `dev` f9e5d41까지 배치·common 코드 변경 없음)
- 배치 서버가 무엇을 하는지는 [README "배치 서버"](../README.md)와 [선제발화 설계](proactive-message.md)에 있다. 이 문서는 **EC2에 올릴 때 필요한 것**만 적는다.
- 비밀값(DB 비밀번호, Redis 비밀번호, Firebase 키 내용)은 이 문서에 없다. 3절 표의 "비밀" 칸을 본다.

## 152번 항목 대조

| 152번이 요구한 항목 | 이 문서 |
| --- | --- |
| 코드 경로·커밋 | 1절 |
| 빌드·실행 | 1절, 2절 |
| 환경변수 | 3절 |
| 수동·예약 트리거, 활성화 | 5절 |
| 중복 방지 | 6절 |
| 정상 종료·재실행 주의사항 | 7절 |
| 정상 판정 방법 | 8절 |

## 1. 코드와 빌드

| 항목 | 값 |
| --- | --- |
| 코드 위치 | `backend/batch/` (Maven 멀티모듈의 한 모듈. `backend/common/`에 의존) |
| 빌드 명령 | `backend/`에서 `./mvnw -pl batch -am -DskipTests package` |
| 산출물 | `backend/batch/target/peachtalk-batch-0.0.1-SNAPSHOT.jar` (실행 jar, 약 120MB) |
| 실행 명령 | `java -jar peachtalk-batch-0.0.1-SNAPSHOT.jar` |
| Java | 21 (메인 API와 같음) |
| 이미지 | 지금 `infra/docker/backend/Dockerfile`은 메인 API만 빌드한다 (`batch/src`를 복사하지 않음). 배치용은 따로 필요하다. 참고안은 부록 |

메인 API 이미지와 **같은 커밋**으로 빌드한다. 배치는 메인 API의 Flyway가 만든 테이블과 자기 엔티티가 맞는지 검사하고(`ddl-auto=validate`), 안 맞으면 뜨지 않는다. 지금 기준으로 `public`에 V18까지 적용돼 있어야 한다.

## 2. 실행 방식

- **상주 프로세스**다. 일회성 잡이 아니다. 안에서 스케줄러가 스캔 잡(매시간 정각)과 발송 폴링(매분)을 돌린다. 외부 cron·Jenkins 트리거가 필요 없다.
- **HTTP 포트가 없다.** 요청을 받지 않으므로 포트 공개·nginx 연결·HTTP 헬스체크 대상이 아니다.
- **상태를 컨테이너에 두지 않는다.** 모든 상태는 DB와 Redis에 있다. 볼륨이 필요 없다.
- **프로필**: 메인 API처럼 `prod`로 띄운다. 배치에는 `application-local.properties`만 있고 DB·Redis 접속 정보가 그 안에 있어서, `prod`에서는 접속 정보를 밖에서 넣어야 한다 (3절). 안 넣으면 `Failed to configure a DataSource`로 뜨지 않는다.
- 시간대: 예약 시각·야간 판단은 설정 `peachtalk.proactive.zone=Asia/Seoul`로 고정돼 있어 컨테이너 `TZ`와 무관하다. `TZ`는 로그 시각 표시에만 영향을 준다.

## 3. 설정 값

메인 API와 같은 방식(`SPRING_CONFIG_IMPORT`로 설정 파일 주입)을 쓰면 된다.

### 환경변수

| 이름 | 서버 값 | 비밀 | 설명 |
| --- | --- | --- | --- |
| `SPRING_PROFILES_ACTIVE` | `prod` | 아니오 | 지정하지 않으면 `local`로 뜬다 |
| `SPRING_CONFIG_IMPORT` | `file:/run/secrets/batch.properties` | 아니오 (경로) | 아래 설정 파일 |
| `AI_CLIENT` | `fastapi` | 아니오 | `fake`면 FastAPI 없이 **가짜 문구를 실제 회원 대화방에 저장**한다. 서버에서는 쓰지 않는다 |
| `AI_BASE_URL` | `http://ai:8000` | 아니오 | 메인 API와 같은 값. 배치는 `POST /proactive`와 `GET /memory/schedules`를 부른다 |
| `PUSH_CLIENT` | `fcm` | 아니오 | `fake`면 푸시를 보내지 않고 로그만 남긴다 |
| `FCM_SERVICE_ACCOUNT_FILE` | 예: `/run/secrets/fcm-service-account.json` | 아니오 (경로) | Firebase 서비스 계정 키 파일의 컨테이너 안 경로. `PUSH_CLIENT=fcm`인데 비어 있거나 파일이 없으면 뜨지 않는다 |

`SCHEDULE_CLIENT`는 넣지 않는다 (없으면 `AI_CLIENT`를 따른다).

### 설정 파일 `batch.properties` (비밀 폴더에 둔다)

| 키 | 비밀 | 설명 |
| --- | --- | --- |
| `spring.datasource.url` | 아니오 | `jdbc:postgresql://db:5432/peachtalk` 형식. 메인 API와 같은 DB |
| `spring.datasource.username` | 아니오 | 4절 "DB 계정" |
| `spring.datasource.password` | **예** | |
| `spring.data.redis.host` / `spring.data.redis.port` | 아니오 | 메인 API와 같은 Redis (대화방 잠금을 공유한다) |
| `spring.data.redis.password` | **예** | 서버 Redis에 `requirepass`가 있으므로 필요 |
| `peachtalk.proactive.scan-cron` / `peachtalk.proactive.send-cron` | 아니오 | 넣지 않으면 기본값(매시간 정각 / 매분). 예약을 끄려면 둘 다 `-` (5절) |

JWT 키·결제·S3 설정은 배치에 필요 없다. `backend.properties`를 그대로 같이 써도 남는 키는 무시되지만, 배치가 볼 필요 없는 비밀이 들어가므로 따로 두는 쪽을 권한다.

### 비밀 파일 1개: Firebase 서비스 계정 키

- JSON 파일이다. Git·Jira·Mattermost 채널에 올리지 않는다. BE(오양호)가 채원 님에게 직접 전달한다.
- 서버 비밀 폴더에 두고 컨테이너에 읽기 전용으로 넣은 뒤, 그 경로를 `FCM_SERVICE_ACCOUNT_FILE`에 적는다.
- 앱 쪽 `frontend/google-services.json`은 공개 설정이라 이미 저장소에 있다. 이 키 파일과 다른 것이다.

## 4. 연결 대상과 권한

| 대상 | 필요한 것 |
| --- | --- |
| PostgreSQL | `public` 읽기·쓰기 + `batch` 스키마 소유 (아래) |
| Redis | 메인 API와 같은 인스턴스. 키 `chat:lock:{conversationId}`만 쓴다 |
| FastAPI(`ai`) | `http://ai:8000`. 인증 헤더는 보내지 않는다 |
| 인터넷(나가는 방향) | FCM 발송에 `fcm.googleapis.com:443`, `oauth2.googleapis.com:443` |

- **네트워크**: `data`는 내부 전용(`internal: true`)이라 여기에만 붙이면 FCM에 못 나간다. 메인 API처럼 `data`와 `application` 둘 다 붙여야 한다.
- **기동 순서**: DB·Redis가 떠 있고, 메인 API가 먼저 한 번 떠서 Flyway가 끝나 있어야 한다. FastAPI는 나중에 떠도 된다 (호출이 실패하면 그 계획만 취소되고 다음 스캔이 다시 잡는다).
- **DB 계정**: 메인 API가 쓰는 BE 계정(`public` 소유)을 같이 쓰는 것을 권한다. 배치는 `public`의 `messages`·`proactive_plans`에 쓰고 `push_tokens`를 지우며, 회원·대화방·캐릭터 테이블을 읽는다. 테이블은 만들지 않는다.
- **`batch` 스키마**: 배치는 뜰 때마다 `CREATE SCHEMA IF NOT EXISTS batch`와 Spring Batch 메타 테이블 생성 스크립트를 실행한다 (이미 있으면 오류를 무시하고 넘어간다). 그래서 둘 중 하나가 필요하다.
  - 배치가 쓰는 계정에 `peachtalk` DB의 CREATE 권한이 있다 → 스키마를 스스로 만든다.
  - 또는 관리자가 미리 `CREATE SCHEMA batch AUTHORIZATION <배치 계정>;`을 실행해 둔다. (이 경로는 로컬에서 확인하지 못했다. 9절)
  - 권한 확인: `SELECT has_database_privilege('<배치 계정>', 'peachtalk', 'CREATE');`

## 5. 예약·수동 실행·활성화

| 잡 | 주기 | 하는 일 |
| --- | --- | --- |
| 스캔 `proactiveScanJob` | 매시간 정각 (`scan-cron`, 기본 `0 0 * * * *`) | 말 걸 대화방을 골라 `public.proactive_plans`에 계획(PLANNED) 저장 |
| 발송 `proactiveSendJob` | 매분 확인 (`send-cron`, 기본 `0 * * * * *`). 보낼 시각이 지난 계획이 있을 때만 잡 실행 | FastAPI로 문구 생성 → `public.messages`에 저장 → FCM 푸시 |

173번의 "담당자 확인 전 예약 활성화하지 않는다"에 맞춰 두 단계로 올리는 것을 권한다.

**1단계. 예약을 끈 채 기동만 확인**

- `batch.properties`에 `peachtalk.proactive.scan-cron=-`, `peachtalk.proactive.send-cron=-`를 넣는다.
- 이 상태에서는 스케줄러 스레드가 없어서 **기동 직후 종료 코드 0으로 끝난다 (정상).** `restart: unless-stopped`로 올리면 재시작을 반복하는 것처럼 보이므로, `docker compose run --rm`처럼 한 번만 실행해서 확인한다.
- 볼 것: 로그에 `The following 1 profile is active: "prod"`, `FCM 푸시 클라이언트 준비됨`, `Started PeachtalkBatchApplication`이 있고 종료 코드가 0. DB에 `batch` 스키마와 메타 테이블 6개(`\dt batch.*`)가 생긴다. 이 단계는 메시지를 만들지도 보내지도 않는다.

**2단계. 예약 활성화 (BE 오양호 확인 뒤)**

- 두 `-` 줄을 지우고 상주로 올린다 (`restart: unless-stopped`).
- 켜는 순간부터 실제 회원에게 메시지가 저장되고 푸시가 나간다. 배치 ↔ FastAPI `/proactive` 연동은 로컬에서 확인했다 (9절). 서버에서는 켜기 전에 BE(오양호)에게 알려 첫 발송을 같이 확인한다.

**수동 실행** (정각을 기다리지 않고 한 번 돌릴 때): 잡 이름과 `runAt`을 넘기고 두 cron을 끈다. 잡이 끝나면 프로세스가 종료된다. 같은 `runAt`으로 다시 돌리면 "이미 완료됨"으로 거절된다.

```bash
java -jar app.jar --spring.batch.job.enabled=true --spring.batch.job.name=proactiveScanJob \
  --peachtalk.proactive.scan-cron=- --peachtalk.proactive.send-cron=- runAt=2026-11-10T15:00
```

## 6. 중복 방지

- **컨테이너는 반드시 1개만 띄운다.** 2개가 동시에 돌면 같은 계획을 둘 다 집어 메시지가 두 번 나갈 수 있다 (서버 1대 기준으로 만들었고, 다중 인스턴스 대비는 없다). 복제본 수를 늘리지 않고, 교체 배포 때는 기존 컨테이너를 내린 뒤 새 컨테이너를 올린다.
- 한 프로세스 안에서는 스케줄러 스레드가 1개라 스캔과 발송이 동시에 돌지 않는다.
- 같은 대화방에 대기 중 계획은 DB 고유 인덱스로 1개만 허용된다.
- 사용자가 채팅 중인 대화방은 Redis 잠금(`chat:lock`)을 못 잡으므로 그 계획은 보내지 않고 취소한다.

## 7. 종료·재시작

- 언제 내려도 데이터가 깨지지 않는다. 계획 1건이 트랜잭션 1개다.
  - 문구 생성 중에 내려가면: 저장 전이므로 그 계획은 PLANNED로 남고, 다시 뜬 뒤 1분 안에 다시 처리된다.
  - 저장 직후·푸시 전에 내려가면: 메시지는 저장돼 있고 푸시만 빠진다. 앱을 열면 보인다.
- Redis 잠금은 60초 뒤 저절로 풀린다. 그동안 그 대화방 1곳은 사용자가 보낸 메시지가 409로 거절되고 앱이 자동으로 다시 보낸다.
- 강제 종료된 잡은 `batch.batch_job_execution`에 `STARTED`로 남는다. 다음 실행은 새 `runAt`이라 막히지 않으므로 지우지 않아도 된다.
- 놓친 스캔을 따로 다시 돌릴 필요는 없다. 다음 정각 스캔이 현재 상태로 다시 계산한다.
- **주의: 오래 멈췄다가 다시 띄울 때.** 멈춘 동안 보낼 시각이 지난 계획은 다시 뜨자마자 한꺼번에 나간다. 발송 시점에는 야간(23~08시) 여부를 다시 보지 않으므로, **밤에 재기동하면 밤에 푸시가 갈 수 있다.** 재기동 전에 밀린 건수를 보고, 많거나 야간이면 BE(오양호)에게 먼저 알린다.

```sql
SELECT count(*) FROM public.proactive_plans WHERE status = 'PLANNED' AND send_at <= now();
```

## 8. 정상 판정

HTTP 헬스체크가 없으므로 컨테이너 상태·로그·DB로 본다.

| 시점 | 정상일 때 보이는 것 |
| --- | --- |
| 기동 직후 | 로그 `FCM 푸시 클라이언트 준비됨`, `Started PeachtalkBatchApplication`. 컨테이너가 재시작 없이 `Up` |
| 매시간 정각 직후 | 로그 `스캔 잡 실행 끝: runAt=..., status=COMPLETED` |
| 보낼 계획이 있을 때 | 로그 `선제발화 전송: plan=..., message=...` → `푸시 발송: member=..., success=1/1, ...` → `발송 잡 실행 끝: ..., status=COMPLETED` |

보낼 계획이 없으면 발송 쪽 로그는 아무것도 안 찍힌다 (정상).

```sql
-- 최근 잡 실행 기록
SELECT job_execution_id, status, exit_code, start_time, end_time
FROM batch.batch_job_execution ORDER BY job_execution_id DESC LIMIT 5;
-- 계획 상태별 건수
SELECT status, count(*) FROM public.proactive_plans GROUP BY status;
```

| 이상 신호 (로그) | 뜻 |
| --- | --- |
| `스캔 잡 실행 실패` / `발송 잡 실행 실패` (ERROR) | DB·Redis 접속 문제 가능성. 다음 주기에 스스로 다시 시도한다 |
| `FastAPI 선제발화 호출 실패` / `FastAPI 일정 조회 실패` (WARN) | `ai` 컨테이너에 못 닿거나 시간 초과. 그 계획은 취소되고 다음 스캔이 다시 잡는다 |
| `푸시 발송 실패` (WARN) | FCM 인증·네트워크 문제. 메시지는 저장돼 있다. 키 파일과 나가는 네트워크를 본다 |
| 기동 실패 `PUSH_CLIENT=fcm이면 FCM_SERVICE_ACCOUNT_FILE...` | 키 파일 경로가 비어 있음 |
| 기동 실패 `Failed to configure a DataSource` | `batch.properties`가 주입되지 않음 |
| 기동 실패 `Schema-validation` | `public` 테이블이 이 이미지보다 옛 버전. 메인 API를 같은 커밋으로 먼저 올린다 |

## 9. 확인한 것과 못 한 것 (2026-11-10, 로컬 PC)

확인함:

- 1절 빌드 명령으로 jar 생성.
- `prod` 프로필 + `SPRING_CONFIG_IMPORT` 설정 파일 주입 + 두 cron `-`로 기동 → `Started` 뒤 종료 코드 0 (약 11초).
- 부록 Dockerfile로 이미지 빌드(691MB) → 로컬 compose 네트워크에서 위와 같은 설정으로 컨테이너 1회 실행 → `Started` 뒤 종료 코드 0. (확인 뒤 이미지는 지웠다. 저장소에는 넣지 않았다)
- `PUSH_CLIENT=fcm` + 키 파일로 기동 → `FCM 푸시 클라이언트 준비됨`. 키 경로를 비우면 종료 코드 1.
- 설정 파일 없이 `prod`로 기동 → `Failed to configure a DataSource`, 종료 코드 1.
- 실제 FCM 발송과 에뮬레이터 수신 (280 작업 때, 2026-11-09).
- 배치 ↔ 실제 FastAPI `/proactive` 연동 (로컬, `AI_CLIENT=fastapi`, IDLE 계획 4건): MESSAGE 1건은 메시지 저장·`SENT`, SKIP 3건(기억 처리 중 1, 이어갈 화제 없음 2)은 `SKIPPED`. FastAPI는 `dev` 코드(af218a0 포함)를 직접 띄웠다.

확인 못 함 (서버에서 확인 필요):

- EC2에서의 기동 전체. 이 문서의 서버 값은 `infra/deploy/` 구성을 읽고 맞춘 것이다.
- BE 계정이 아닌 계정, 또는 DB CREATE 권한이 없는 계정으로 `batch` 스키마를 미리 만들어 두는 경로.
- Redis 비밀번호가 있는 환경 (로컬 Redis는 비밀번호가 없다. `spring.data.redis.password`는 Spring 표준 키다).
- 배치 ↔ FastAPI `/proactive`(S15P31C109-305)에서 BLOCKED 응답과 SCHEDULE 트리거의 실제 연동, 그리고 서버에서의 배치 ↔ `ai` 컨테이너 연동.
- 메모리·CPU 사용량 실측값은 없다.

## 10. 푸시까지 되려면 같이 필요한 것

- 메인 API 이미지도 280 이후 커밋이어야 한다. 기기 토큰 등록 API(`POST /api/members/me/push-tokens`)와 V16 마이그레이션이 거기 있다.
- 앱은 개발용 빌드 또는 APK여야 한다 (Expo Go는 Android 원격 푸시를 받지 못한다).

## 부록. 배치용 Dockerfile 참고안

`infra/docker/backend/Dockerfile`에서 대상 모듈만 바꾼 것이다. 빌드 컨텍스트는 `backend/`. 로컬에서 빌드·실행을 확인했다 (9절). 파일 위치와 이름은 인프라에서 정한다.

```dockerfile
FROM eclipse-temurin:21-jdk AS build
WORKDIR /app
COPY .mvn/ .mvn/
COPY mvnw pom.xml ./
COPY common/pom.xml common/pom.xml
COPY common/src/ common/src/
COPY api/pom.xml api/pom.xml
COPY batch/pom.xml batch/pom.xml
COPY batch/src/ batch/src/
RUN bash ./mvnw --batch-mode --no-transfer-progress \
    -pl batch -am -DskipTests package

FROM eclipse-temurin:21-jre
WORKDIR /app
COPY --from=build /app/batch/target/*.jar app.jar
ENTRYPOINT ["java", "-jar", "app.jar"]
```
