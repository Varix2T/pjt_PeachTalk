# PeachTalk 실행 환경

현재 관련 Jira: 서버 실행 환경 준비 165~167번 · 서버용 Compose 및 배포·연결 검증 168~178번. 전체 작업 번호와 인수·외부 서비스 범위는 아래 참조 기준에서 확인한다.

- 현재 작업 번호는 [Jira 스토리 참조 기준](docs/jira-story-map.md)을 따른다. 기존 9개 기준 티켓은 삭제됐으며 실행 범위는 36개 독립 스토리로 이관됐다.
- 2026-10-26 확인: 인수 문서 MR !36·!49·!51은 dev 반영 완료다. 문서 병합과 담당자 입력 확보·실제 서버 검증 완료는 구분한다.

| 파일 | 용도 | 현재 상태 |
|---|---|---|
| [compose.local.yaml](compose.local.yaml) | 각 팀원 PC에서 개발·검증 | PostgreSQL·Redis·AI·Spring 메인 API 구성 및 로컬 기동 확인 |
| [서버 Compose](deploy/README.md) | EC2 DB·Redis·AI·BE | 구성·구문 검사 기록 확보. 실행·연결 결과는 후속 기록과 구분 |
| [compose.prod.yaml](compose.prod.yaml) | 과거 EC2 준비 파일 | 빈 서비스 정의. 현재 배포에 사용하지 않음 |

로컬과 EC2 구성은 서로 합치지 않는다. 서버 파일 조합은 운영 안내에 명시된 경우에만 사용한다.
파일 삭제나 프로젝트 이름 변경으로 기존 컨테이너·볼륨이 자동 정리되지는 않는다.

## 완료된 로컬 검증 기록 (기존 67·115번, 2026-10-22)

- 당시 검증 기준 dev: 0ac3cbe. 67번 입력 a425077 전체가 115번 MR !40을 통해 dev에 포함됐으며 [기존 MR !48](https://lab.ssafy.com/s15-final/S15P31C109/-/merge_requests/48)은 Merged 상태다. 새 Dockerfile·Compose를 다시 만들 필요가 없다.
- 로컬 결과: AI·BE 이미지 빌드·기동, DB·Redis·AI healthy·backend Up, Redis PONG, AI /health·BE /api/health 정상 응답을 채원이 확인했다.
- [115번 검증 기록](ci/README.md)의 최신 결과: 모든 테스트 통과, Service image build가 건너뛰지 않고 실행, Finished: SUCCESS를 채원이 확인했다. 과거 이미지 입력 대기는 해소됐다. 안내 소스는 41d028e이며 실제 빌드 번호·개별 이미지 ID 원문 등 미수령 증거는 임의 기재하지 않는다.
- 기존 67·115번은 완료된 로컬 구성·CI 검증 이력이다. 현재 서버 구성·배포 작업은 165~178번에서 관리한다. 이번 문서 정정에서 새 실행이나 Jira 상태 변경은 하지 않았다.
- 별도 Batch 명세는 152번, Redis 업무·운영 요구는 156번, 관리자 웹 배포 입력은 160번에서 인수한다. BE 설정·인수 자료 대조는 150·154번, DB 권한·복구 절차는 155·157번, 모바일 환경 안내는 158번이다. EC2 점검은 161·163·164번, 호스트 준비는 165~167번, 서비스별 배포·연결은 168~178번에서 각 산출물 확보 후 검증한다.
- compose.prod.yaml은 services:{}인 준비 파일이다. 서버용 서비스·Nginx·인증·메모리 정책·HTTPS·실제 배포를 완료한 것이 아니다. AI 로컬 DB의 pgvector null·ai_schema false 및 업무 기능 미검증도 아래에 보존한다.

## EC2 구성 준비

현재 EC2 실행 안내는 [서버 Compose 운영 안내](deploy/README.md)를 따른다. DB·Redis·AI·BE 구성, 구문 검사 및 기존 이미지 출처 확인이 기록돼 있다. 해당 기록은 최신 dev 이미지 기동, 공용 HTTPS 또는 자동 배포 성공을 뜻하지 않는다.

### 확정한 방향

- 최신 기준은 [아키텍처 MD](../docs/architecture/architecture_latest.md)다.
- Nginx가 외부 진입점이며 DB·Redis는 호스트 포트를 공개하지 않고 내부 연결한다.
- Spring Batch는 메인 API와 **별도 실행 단위**다. 선제발화 계획 생성·저장 → FastAPI 메시지 생성 요청 → FCM 푸시 발송을 담당한다.
- 별도 Batch 구조 자체는 확정됐다. 미수령 항목은 코드 위치·실행 방법·필요 설정·트리거 등이며, 인프라에서 업무 코드를 대신 만들지 않는다.
- 로컬 검증에 사용한 AI·BE Dockerfile은 재사용하고 서버별 차이는 Compose 설정으로 분리한다.

### 서버 구성 전 준비와 대기 사항

| 구분 | 현재 처리 |
| --- | --- |
| 로컬 준비 | AI·BE 이미지 빌드·기동 결과와 환경변수·연결 정보를 정리 |
| 서버 정보 | EC2 수령 완료. SSH 접속·사용 권한은 161번, OS·자원·시간은 163번, 기존 서비스·포트·방화벽 제한은 164번에서 점검 |
| Batch 실행 명세 | 담당자 코드 경로·빌드/실행 명령·환경변수·실행 트리거·중복 실행 방지 정보 인수 대기 |
| 서버 구성 | 정보 확보 후 이미지 태그/배포 방식·실행 프로필·인증·권한·영속 볼륨/백업을 구성 |
| 외부 진입·운영 검증 | Nginx 경로·도메인/TLS 조건·헬스체크·재시작·로그 정책 정리 후 후속 서버 작업에서 검증 |

로컬 테스트 계정·비밀번호를 서버에 복사하지 않는다. 실제 비밀값·서버 접속 정보는 저장소에 기록하지 않는다. 미수령 값은 임의 확정하지 않고 대기로 남긴다. 공용 HTTPS·자동 배포·복구는 각 실제 검증 기록으로 판정한다.

## Nginx 사전 검증 파일 정리

기존 compose.yaml은 18080 포트의 Nginx 기본 페이지 확인용이었으며 이번에 제거했다.
실제 서비스용 Nginx를 제거한다는 의미가 아니며, EC2 구성 시 필요한 라우팅 설정과 함께 추가한다.
2026-10-12의 검증 이력은 날짜별 개발 로그와 Git 이력에 남는다.
기존 테스트 컨테이너·네트워크·이미지·볼륨을 이번 작업에서 삭제하거나 중지하지 않았다.

## 로컬 서비스 검증 환경

서버용 최종 설정이 아닌 로컬 검증용 구성이다.
버전은 팀 최종 확정 전이며, DB 계정은 로컬 테스트 전용이다.
Redis는 인증 미설정 상태이므로 공용 서버에 그대로 사용하지 않는다.

### 실행

Docker Desktop 실행 후 저장소 최상위의 Git Bash에서 수행한다.

```bash
docker compose -f ./infra/compose.local.yaml config --quiet
docker compose -f ./infra/compose.local.yaml up -d --build
docker compose -f ./infra/compose.local.yaml ps
```

이 파일은 PostgreSQL·Redis·AI·Spring 메인 API를 실행한다. Nginx와 Batch는 포함하지 않는다.

### 연결

- PostgreSQL: PC에서 `127.0.0.1:5432`로 접속
- 포트 변경: 실행 시 `DB_PORT` 지정 및 앱의 DB 접속 포트도 변경
- Redis: 로컬 PC에서 127.0.0.1:6379로 접근 가능. EC2 구성에서는 호스트에 게시하지 않는다.
- 같은 Compose 네트워크의 컨테이너에서는 `db:5432`, `redis:6379` 사용
- PC에서 직접 실행하는 Spring은 127.0.0.1:6379를, Compose 내부의 Spring은 redis:6379를 사용한다.

### 과거 로컬 검증 결과

- PostgreSQL 17.11 접속·상태 검사 정상
- pgvector 0.8.7 사용 가능, 확장은 아직 활성화하지 않음
- PostgreSQL 재시작 후 SQL 접속 정상
- Redis 상태 검사와 PING 응답 정상
- Redis 테스트 키 저장 후 정상 재시작했을 때 값 유지 확인
- 검증용 Redis 키 삭제 완료

AI 스키마와 pgvector 활성화는 AI 담당자의 마이그레이션 절차를 따른다.
AI·BE 이미지 빌드와 기동을 확인했다.
AI `/health`는 정상이며 `/health/db`에서 PostgreSQL 연결을 확인했다.
AI 마이그레이션은 미적용 상태로 `pgvector`는 `null`, `ai_schema`는 `false`다.
BE는 DB·Flyway 오류 없이 시작됐으며 `/api/health`가 HTTP 200, `status UP`을 반환했다.
Redis PING은 `PONG`을 반환했다.
Spring의 Redis 업무 기능·AI 기능 통합·비정상 종료 시 데이터 보존은 미검증이다.

### 종료와 데이터 보존

```bash
docker compose -f ./infra/compose.local.yaml down
```

일반 종료에서는 데이터 볼륨이 유지된다.
`down -v`는 데이터 볼륨까지 삭제하므로 일반 종료에 사용하지 않는다.

### 프로젝트 분리

이 구성은 `name: peachtalk-local`을 사용한다. EC2용 peachtalk-prod와 프로젝트·볼륨을 분리한다.

고정 `container_name`을 사용하지 않으며, 컨테이너 이름은 Compose가 생성한다.
서비스에 명령을 실행할 때는 `docker compose ... exec db` 또는
`docker compose ... exec redis`를 사용한다.

프로젝트 이름 변경으로 새 데이터 볼륨을 사용한다.
이전 `infra` 프로젝트의 데이터는 자동 이전되지 않으며,
기존 볼륨은 별도로 삭제하지 않았다.
