# BE 서비스 실행 정보 인수 기록

- Jira: S15P31C109-150 / 관련: S15P31C109-152, S15P31C109-154
- 최신 대조일: 2026-10-26 / 소스 기준: dev 758641d (아키텍처 v3). 기존 2026-10-21 인수 기록에 최신 정적 확인 결과를 반영했다.
- 기존 62번의 설정 인수·Batch 실행 자료·미수령 대조를 각각 위 스토리로 이관했다. MR !36과 기존 브랜치·커밋 이력은 유지한다.
- 근거: BE 담당자 답변과 저장소 정적 검토. 이번 문서 작업에서 빌드·서비스 실행은 하지 않았다.
- 현재 참조는 [Jira 스토리 기준](jira-story-map.md)을 따른다. MR !36은 dev에 병합됐으며 문서의 확보 정보와 150·152·154번의 남은 인수를 구분한다. 아래 5절은 병합 준비 당시 수행 기록이다.

## 현재 서버 설정 기준 — 2026-11-05

- BE는 Maven 멀티모듈이며 API 설정 예시는 [api/.env.example](../../backend/api/.env.example), 실행 명령은 [BE README](../../backend/README.md)를 따른다. 루트 backend에서 Maven Wrapper를 실행한다. public Flyway V1~V10 파일은 저장소 확인 범위이며 운영 적용 결과와 구분한다.
- [서버 Compose 운영 안내](../deploy/README.md)의 prod 및 외부 backend.properties 주입 구성을 사용한다. DB·Redis 인증 입력과 실제 기동·접속 검증을 구분하며, 로컬 REDIS_HOST/PORT를 운영 인증 계약으로 대체하지 않는다.
- 서버 기동에는 JWT 키와 BILLING_KEY_SECRET이 필요하다. 실제 토스페이먼츠 빌링키 결제 선택 시 PAYMENT_GATEWAY=toss와 TOSS_SECRET_KEY가 필요하며, fake 동작은 실제 결제 검증이 아니다. 회원 이미지 S3 설정과 후속 TTS 음성 저장은 별개다.
- 아키텍처 v4에 BE–AI POST /chat 계약과 실연동 이력이 있다. 최신 이미지의 서버 경로 재검증 및 서버 간 인증은 172번에서 별도로 확인한다.

## 1. 메인 API 정보 확보 완료

| 항목 | 인수 내용·근거 |
|---|---|
| 코드·빌드 | backend/, Java 21·Spring Boot 4.1.1, Maven Wrapper 3.9.15. [pom.xml](../../backend/pom.xml), [.mvn/wrapper/maven-wrapper.properties](../../backend/.mvn/wrapper/maven-wrapper.properties) |
| 실행·테스트 | backend/에서 ./mvnw spring-boot:run / ./mvnw test. [실행 안내](../../backend/docs/local-db-setup.md), MR !37에서 확인. 앱 전체 테스트는 DB 필요 |
| 프로파일·포트 | 기본 local, 8080, context-path /api. [application.properties](../../backend/api/src/main/resources/application.properties) |
| 설정 주입 | [backend/.env.example](../../backend/api/.env.example) 및 [application-local.properties](../../backend/api/src/main/resources/application-local.properties). OS 환경변수로 주입 가능 |
| DB 변수 | DB_HOST, DB_PORT, DB_NAME, DB_USERNAME, DB_PASSWORD |
| Redis 변수 | REDIS_HOST, REDIS_PORT |
| Docker 연결 방향 | Spring도 Docker로 실행. 같은 Compose 네트워크에서 DB_HOST=db, DB_PORT=5432, REDIS_HOST=redis, REDIS_PORT=6379. Redis 호스트 포트 추가 불필요 |

현재 .env.example의 localhost는 PC 직접 실행 예시다. 컨테이너에서는 위 내부 주소로 주입한다. 실제 비밀값은 문서·Git에 기록하지 않는다.

## 2. 초기화·스키마·확인 방법 인수 완료

- 담당자 답변: 별도 수동 초기화 없음. Spring 시작 시 Flyway가 제공된 SQL을 public 스키마에 적용하며 Redis는 초기화 불필요.
- Spring의 public/Flyway 관리는 설정 및 담당자 답변으로 확인했다. AI는 ai/Alembic을 사용한다. 아키텍처 v3 기준 public은 Spring·Batch만 읽고 쓰며 FastAPI는 public을 읽지 않는다. 페르소나·대화 이력은 Spring이 FastAPI 요청으로 전달한다. 실행 문서의 'public 최종 확인 필요'는 답변 이전 문구로 구분하며 같은 질문을 반복하지 않는다.
- 현재 dev의 backend/api/src/main/resources/db/migration/에는 V1~V10 SQL이 있다. 과거 .gitkeep만 있던 시점과 구분한다. 파일 존재만으로 서버 적용·업무 테이블 생성 완료를 판단하지 않으며 담당자 산출물을 그대로 사용한다.
- GET /api/health의 status UP은 서버 생존 확인이다. DB·Redis 연결 성공을 보장하지 않는다.
- DB 시작 로그와 public.flyway_schema_history는 DB/Flyway 동작 근거다. 해당 이력 테이블만으로 모든 업무 테이블 생성 완료를 판단하지 않는다.
- Redis는 지연 연결하므로 Spring 시작 로그만으로 검증하지 않는다. 실제 서버의 Spring Redis 접속 확인은 171번에서 수행하고, 인프라 PING과 토큰 기능 검증을 구분한다.
- 현재 구성·격리된 CI 테스트 준비를 위해 테이블 목록이나 Flyway 초기화를 추가로 질문할 필요 없다. 실제 오류·상충 근거가 생기면 먼저 저장소와 결과를 대조한다.

## 3. 남은 외부 인수: 별도 Batch

최신 아키텍처 MD는 별도 Spring Batch 서버의 선제발화 계획 생성·저장, FastAPI 메시지 생성 요청, FCM 푸시 발송을 명시한다. 분리 여부를 다시 질문하지 않는다.

- 양호님 답변 대기: 코드 위치·실행 명령/프로파일·자동 예약 또는 외부 호출 조건·필수 환경변수.
- 담당자가 README·.env.example·MR로 공유하면 먼저 읽고 없는 필수 정보만 확인한다.
- Batch 준비가 끝나기 전 메인 API·AI 테스트용 Jenkinsfile 작성까지 중단할 필요는 없다.

## 4. 역할·완료 범위

150번에서 메인 API·서버 설정을 인수하고, Batch 실행 자료는 152번, 전체 미수령 대조는 154번에서 추적한다. 이번 dev 동기화로 외부 인수가 완료되거나 Jira 상태가 자동 변경되는 것은 아니다.
67번 Dockerfile·Compose와 115번 격리된 테스트 환경은 기존 검증 결과를 재사용한다. 서버 적용·연결은 168~174번 관련 스토리에서 검증한다. 앱·SQL·업무 테스트를 임의 변경하지 않는다.

## 5. 최신 dev 반영 확인 — 2026-10-26

- dev 758641d를 MR !36 작업 브랜치에 병합하고 10월 20·21일 로그 충돌은 양쪽 기록을 보존해 해결했다. dev로의 병합은 수행하지 않았다.
- backend/README.md·.env.example·설정·마이그레이션을 대조했다. JWT_PRIVATE_KEY·JWT_PUBLIC_KEY 입력이 추가됐으며 서버에서는 실제 키를 안전하게 주입해야 한다. 실제 비밀값은 기록하지 않는다.
- Redis 입력은 여전히 REDIS_HOST·REDIS_PORT이며 인증 입력 지원을 임의로 확보 처리하지 않는다. Batch 실행 명세 미수령 기록도 유지한다.
- 이번 검증은 문서·상대 링크·충돌 기록 보존·공백 검사다. 앱·컨테이너·마이그레이션·기능 테스트는 실행하지 않았다.

## 최신 설정 대조 — 2026-10-29

[150번 설정별 근거·확보/미수령·제공자·후속 티켓 대조](be-settings-intake-2026-10-29.md)를 추가했다. 기준은 원격 dev 1994a91이며, JWT·BE–AI·S3·회원 이벤트 설정과 SES/서버 프로필/Redis 인증의 남은 입력을 구분한다. 위 2026-10-26 기록은 보존한다. 실제 운영 설정 적용·서비스 검증·Jira 상태 변경을 뜻하지 않는다.
