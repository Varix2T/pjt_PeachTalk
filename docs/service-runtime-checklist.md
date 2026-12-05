# 서비스 실행·설정 인수 목록

- Jira: S15P31C109-66. 최초 확인 dev: 5e44ab7. 2026-10-22에 67번 상태를 최신 dev 0ac3cbe 기준으로 갱신했다.
- 기존 확인 목록을 현행화한 단일 인수 색인이다. 상세 실행·업무 설계는 아래 담당자 원본 문서를 따른다. 실제 키·비밀번호는 기록하지 않는다.
- 표의 확보/대기는 정보 인수 상태다. 기능 구현 완료·Jira 완료 상태와 구분한다. 이번 작업은 정적 검토이며 서비스·SQL·테스트를 실행하지 않았다.
- 2026-10-26 참조 갱신: [현재 Jira 스토리 기준](../infra/docs/jira-story-map.md). 최초 소스·실행 결과의 날짜는 보존하며 현재 상태는 Jira를 따른다. 66·67·68·114·115·116번은 Jira 완료 상태이고 MR !36·!49·!51은 dev에 병합됐다.
- EC2 수령 완료. 서버 점검은 161·163·164번, 호스트 환경은 165~167번, 서비스별 배포·연결은 168~178번에서 각 선행 조건에 따라 진행한다.

## 현재 서버 설정 기준 — 2026-11-05

- BE는 Maven 멀티모듈이며 API 설정 예시는 [api/.env.example](../backend/api/.env.example), 실행 명령은 [BE README](../backend/README.md)를 따른다. 루트 backend에서 Maven Wrapper를 실행한다. public Flyway V1~V10 파일은 저장소 확인 범위이며 운영 적용 결과와 구분한다.
- [서버 Compose 운영 안내](../infra/deploy/README.md)의 prod 및 외부 backend.properties 주입 구성을 사용한다. DB·Redis 인증 입력과 실제 기동·접속 검증을 구분하며, 로컬 REDIS_HOST/PORT를 운영 인증 계약으로 대체하지 않는다.
- 서버 기동에는 JWT 키와 BILLING_KEY_SECRET이 필요하다. 실제 토스페이먼츠 빌링키 결제 선택 시 PAYMENT_GATEWAY=toss와 TOSS_SECRET_KEY가 필요하며, fake 동작은 실제 결제 검증이 아니다. 회원 이미지 S3 설정과 후속 TTS 음성 저장은 별개다.
- 아키텍처 v4에 BE–AI POST /chat 계약과 실연동 이력이 있다. 최신 이미지의 서버 경로 재검증 및 서버 간 인증은 172번에서 별도로 확인한다.

## 1. 기존 자료와 출처

| 자료 | 내용·현재 기준 |
| --- | --- |
| [아키텍처 MD](architecture/architecture_latest.md), [팀 담당표](team.md) | v3, API·Batch public 소유/AI ai 소유. Batch는 별도 실행 단위 |
| [BE README](../backend/README.md), [로컬 DB 안내](../backend/docs/local-db-setup.md) | 메인 API 실행·정상 상태. 일부 오래된 설명은 아래 주의사항 참고 |
| [AI 인수 기록](../infra/docs/ai-runtime-handoff.md), [AI README](../ai-service/README.md) | 팀 Python 합의·외부 API·마이그레이션·실행 명령 |
| [BE 환경변수](../backend/api/.env.example), [AI 환경변수](../ai-service/.env.example) | 이름·로컬 예시. 실제 비밀값 수령과 구분 |
| [FE 실행 안내](../frontend/docs/README.md), [FE 설정](../frontend/src/services/apiConfig.ts), [FE 환경변수](../frontend/.env.example) | Expo 실행과 공개 API 주소 설정. useMock=true |
| [현재 dev Compose](../infra/compose.local.yaml) | DB·Redis·AI·BE 통합 정의. 67번 a425077은 115번을 통해 dev에 반영됨 |
| [67번 MR !48](https://lab.ssafy.com/s15-final/S15P31C109/-/merge_requests/48) | a425077, AI·BE Dockerfile·local Compose, prod 빈 준비 파일, 사용자 로컬 검증 결과. 현재 Merged |
| [BE 인수 문서](../infra/docs/be-runtime-handoff.md), [MR !36](https://lab.ssafy.com/s15-final/S15P31C109/-/merge_requests/36) | dev 반영 완료. 설정 150번·Batch 인수 152번·미수령 대조 154번 |
| [DB·Redis 인수 문서](../infra/docs/db-redis-runtime-handoff.md), [MR !49](https://lab.ssafy.com/s15-final/S15P31C109/-/merge_requests/49) | dev 반영 완료. DB 권한 155번·Redis 요건 156번·백업/복구 절차 157번 |
| [FE 인수 문서](../infra/docs/frontend-runtime-handoff.md), [MR !51](https://lab.ssafy.com/s15-final/S15P31C109/-/merge_requests/51) | dev 반영 완료. 모바일 환경 158번·관리자 웹 배포 입력/제외 합의 160번 |
| [115번 MR !40](https://lab.ssafy.com/s15-final/S15P31C109/-/merge_requests/40) | 기존 Jenkins #1·Replay 검증과 최신 이미지 빌드 포함 SUCCESS 기록. 65개는 과거 실행 수치이며 새 결과 수치가 아님. dev 반영 완료 |

### 코드·이미지 기준 식별

- 전체 소스 스냅샷: dev 5e44ab7. 아래 경로별 마지막 변경 커밋은 해당 스냅샷 안의 변경 추적용이며, 서로 다른 실행 버전을 조합하라는 뜻이 아니다.
- backend/: 2838266, ai-service/: f8daa06, frontend/: 1962948, dev DB·Redis Compose: ed9b8d5.
- AI·BE Dockerfile/통합 Compose: !48 a425077, 현재 dev 반영 완료. 이미지 이름 peachtalk-local-ai·peachtalk-local-backend는 로컬 빌드 이름이며 서버 레지스트리 태그·digest는 미수령/미생성이다.
- DB/Redis 이미지 태그는 Compose의 pgvector/pgvector:0.8.7-pg17, redis:7.4. Batch·관리자 웹 산출물 커밋·이미지는 미수령이다.
- DB·Redis 상세 준비안은 [인수 문서](../infra/docs/db-redis-runtime-handoff.md)를 참조한다. 과거 근거는 [MR !49](https://lab.ssafy.com/s15-final/S15P31C109/-/merge_requests/49) 59d549c이며 현재 후속은 155·156·157번이다. 이 목록에 상세 복구 절차를 중복 작성하지 않는다.

## 2. 서비스별 실행 정보

| 항목 | Spring 메인 API | FastAPI AI | 별도 Spring Batch |
| --- | --- | --- | --- |
| 코드 위치 | backend/ 확보 | ai-service/ 확보 | 코드·커밋 인수 대기. README의 미래 패키지 구조 예시를 실행 코드로 판단하지 않음 |
| 언어·도구 | Java 21, Spring Boot 4.1.1, Maven Wrapper 3.9.15 | 팀 합의 Python 3.11.9, requirements.txt(실행)·requirements-dev.txt(테스트) | 공통 기술은 Spring Batch. 실제 빌드/실행 입력은 대기 |
| 빌드·실행 | backend/에서 ./mvnw package, ./mvnw spring-boot:run. Windows는 mvnw.cmd 사용 가능 | ai-service/에서 pip install -r requirements.txt, 개발 fastapi dev main.py | 코드 위치·빌드/실행 명령·프로필 대기 |
| 컨테이너 입력 | !48의 infra/docker/backend/Dockerfile, Compose backend. JAR 실행 | !48의 infra/docker/ai/Dockerfile, Compose ai. python -m uvicorn main:app --host 0.0.0.0 --port 8000 | 임의 Dockerfile·서비스를 만들지 않음 |
| 설정 이름 | DB_HOST, DB_PORT, DB_NAME, DB_USERNAME, DB_PASSWORD, REDIS_HOST, REDIS_PORT, SPRING_PROFILES_ACTIVE | APP_ENV, DATABASE_URL, APP_TIMEZONE, GMS_API_KEY, GMS_BASE_URL | 필수 환경변수·주입/활성화 조건 대기 |
| 포트·연결 | 8080, /api. !48은 내부 db:5432·redis:6379 | 8000. !48 DATABASE_URL 호스트 db:5432 | 서버 포트 필요 여부·실행 트리거 대기 |
| 정상 상태 | /api/health → HTTP 200·status UP. 서버 생존이며 Redis 기능 성공 아님 | /health → status ok. /health/db는 DB·vector·ai schema 상태 | 실행 결과·완료/실패 판정 방법 대기 |
| 초기화 | Flyway public. 현재 dev에 V1~V10 파일 제공. 별도 수동 초기화 불필요 답변 확보 | 기존 Alembic upgrade head, current. ai/확장/메모리 테이블 담당자 코드 | public 사용 방향 확보. Batch 고유 명령·설정은 대기 |
| 외부/내부 호출 | POST /chat 계약·실연동 이력 확보. 토스페이먼츠 빌링키 결제·서버 입력은 아래 현재 설정 기준 참고 | GMS 외부 API, 추가 모델/GPU/OS 패키지 없음 답변 확보. 현재 채팅 경로의 TTS/S3는 후속 | 계획 생성·저장→FastAPI 메시지 요청→FCM 발송. 실제 접속 설정 대기 |
| 중지·재시작 | 컨테이너는 Compose stop/up. 상태·DB 업무 기능 정상 판정은 담당자 산출물 기준 | 마이그레이션을 시작 시 자동 실행하지 않음. 종료 시 비동기 기억 처리 보장까지 미검증 | 실행 주기·트리거·중복 실행 방지·중단/재시작 주의사항 대기 |

## 3. 저장·네트워크·설정 주입

- DB 내부 db:5432, Redis 내부 redis:6379. 로컬 DB 호스트 포트만 127.0.0.1:${DB_PORT:-5432}; !48 AI는 ${AI_PORT:-8000}, BE는 ${BACKEND_PORT:-8080}을 loopback에 게시한다. 실제 서버 주소는 미기입이다.
- DB volume peachtalk-db-data → /var/lib/postgresql/data, Redis peachtalk-redis-data → /data, 프로젝트 peachtalk-local. down은 유지, down -v는 삭제다.
- Redis: 로그인 토큰·블랙리스트 용도, AOF·정상 재시작 보존 확인. 카운터는 미정. TTL·키 규칙·장애 시 업무 요구는 BE 인수 대기, 메모리/제거 정책·서버 인증은 인프라 후속 합의다.
- PC 직접 실행의 .env.example localhost와 Docker 내부 서비스 이름을 구분한다. !48은 Compose environment로 주입하며 실제 .env를 이미지에 복사하지 않는다.
- BE Redis 설정은 host/port만 확인됐다. Redis 서버 인증 적용에 필요한 BE 입력 지원은 156번에서 인수한다. 인증이 이미 연결됐다고 추측하지 않는다.
- 서버용 비밀값 전달·서비스 계정/권한·백업 정책은 서버 후속 단계에서 확정한다. 로컬 공통 테스트 계정을 서버 최종 계정으로 해석하지 않는다.
- Nginx는 /api·/admin 경로 방향만 확보했다. 서버 실행 구성은 !48 prod의 services:{}로 미정의이며 배포 완료가 아니다.

## 4. FE·관리자 웹 인수 상태 (158·160번)

- 모바일 공개 주소 설정은 EXPO_PUBLIC_API_BASE_URL이며 apiConfig.ts가 읽는다. 공개 변수에는 키를 넣지 않는다. useMock=true이므로 주소 설정만으로 실제 BE 연동 완료가 아니다.
- frontend/package.json과 실행 안내에 Node.js 22.13 이상, Expo ~57.0.0, React Native 0.86.3 및 npm ci/start/typecheck 명령이 있다. 이는 개발 실행 정보이며 APK 빌드/서명 명세 확보와 구분한다.
- 관리자 웹은 아키텍처상 React 정적 파일 /admin 서빙이다. 별도 산출물 위치·빌드 명령·이번 배포 포함 여부는 미수령이다. 모바일 frontend를 관리자 정적 산출물로 임의 사용하지 않는다.
- 모바일 환경 적용 안내는 158번, 관리자 웹 배포 입력 또는 제외 합의는 160번에서 기존 코드를 우선 대조하고 부족한 것만 담당자에게 확인한다. 스토어 출시는 범위 밖이다.

## 5. 최신 변경·검증 상태 주의

- dev 5e44ab7에 backend README 및 Flyway V1 회원/약관·V2 구독/결제·V3 플랜 seed가 추가됐다. 과거 .gitkeep만 존재/No migrations found 설명과 Jenkins #1·67 로컬 결과를 최신 SQL 적용 완료로 사용하지 않는다.
- 새 SQL의 테이블 목록·초기화 방식을 담당자에게 다시 물을 필요는 없다. 기존 파일을 그대로 사용한다. 115번 최신 CI의 전체 테스트·이미지 빌드 SUCCESS 기록은 확보했으며 실제 로컬/서버 DB의 적용 상태까지 동일하다고 해석하지 않는다.
- backend/docs의 public 최종 확인 필요는 기존 담당자 답변·설정·최신 아키텍처로 해소됐다. Redis 호스트 포트 공개 설명은 PC 직접 실행 예시이며 Docker 방향에서는 불필요하다.
- 과거 AI README의 compose.yaml 참조·public 읽기 허용 문구는 현재 기준이 아니다. 서버 실행은 아래 운영 안내, DB 접근은 아키텍처 v4의 ai 스키마 책임을 따른다.
- !48 로컬 AI /health/db: 연결 성공이나 pgvector null·ai_schema false로 AI 마이그레이션 미적용. Jenkins 임시 DB의 Alembic 적용 성공과 별개다.

## 6. 부족한 정보만 정리

| 구분 | 남은 항목 | 다음 처리 |
| --- | --- | --- |
| 외부 인수 | Batch 코드·빌드/실행·설정·트리거/중복 방지·중단 조건 | 양호 답변/README를 152번에서 인수. 별도 서버 여부는 재질문하지 않음 |
| 외부 인수 | Redis TTL/키 규칙·장애/유실 시 토큰 처리 요구, 인증 입력 지원. 카운터는 기존 답변대로 미정 | 156번에서 BE 자료 대조. 다른 티켓 질문과 취합 후 전달 |
| 외부 인수 | 관리자 웹 산출물·빌드·라우팅·배포 포함 여부, 모바일 환경 적용 안내 | 관리자 웹 160번·모바일 158번에서 최소 확인 |
| 인프라 후속 | 서버 인증·권한·자원·백업, 실제 외부 연동값 | 점검 161·163·164번, 호스트 165~167번, 배포 168~178번, S3 183~186번, SES 187~189번의 합의 범위에서 처리 |

일부 미수령이어도 출처와 상태를 구분한 목록 작성은 가능하다. 이 목록이 채워졌다는 이유로 Batch·FE·실제 배포를 완료 처리하지 않는다. 새 모델·API·업무 스키마를 설계하지 않으며 필요할 때 담당자 산출물을 갱신해 연결한다.

## 7. Jira 완료 기준 대조

- Jira 66번 완료 기준: "필수 설정의 출처와 수령 상태를 구분한 목록을 작성한다. 모르는 값을 추측해 채우지 않는다."
- 서비스·코드/커밋/이미지 식별은 1~2절, 명령·포트·상태 확인은 2절, 연결·외부 API·Nginx는 2~4절, 볼륨·보존·환경별 주입은 3절, 미수령·차단 사유와 후속 처리는 4~6절에 기록했다.
- Redis 연결·인증·영속성·메모리·TTL도 확보/미수령/미확정으로 구분했다. 인증·메모리 값을 임의 확정하지 않았다.
- Jira는 일부 미수령 상태에서도 목록 작성이 가능하다고 명시한다. Batch·Redis·관리자 웹 답변 수령 및 실제 배포 성공을 66번의 추가 완료 조건으로 삼지 않는다.
- 채원 요청대로 질문은 추후 다른 티켓과 합쳐 전달한다. Batch는 이미 문의한 상태라 재질문하지 않는다. 이번 작업에서 메시지를 보내지 않았다.
- 66번은 문서 작성·출처/상태 검토와 MR !50 dev 병합을 마쳤고 2026-10-26 조회 시 Jira 완료 상태다. 분할된 인수·서버 검증 스토리의 완료를 뜻하지 않으며 이번 참조 갱신으로 상태를 변경하지 않는다.

## 2026-10-29 BE 설정·미수령 대조

[150·154번 최신 대조 목록](../infra/docs/be-settings-intake-2026-10-29.md)에 원격 dev 1994a91 및 MR !36·!70·!74·!85·!91의 설정 근거, 확보/적용 대기/미수령, 제공자와 후속 티켓을 기록했다. 기존 표와 날짜는 과거 인수 이력으로 보존하며 최신 BE 설정 판단에는 이 목록을 함께 확인한다. 152번 Batch 인수 대기와 실제 서버 적용은 별개로 추적한다. 실제 비밀값·새 실행 결과는 포함하지 않는다.
