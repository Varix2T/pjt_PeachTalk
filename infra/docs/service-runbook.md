# 서비스 실행·재배포 안내 [S15P31C109-68]

- 현재 Jira 연결은 [스토리 참조 기준](jira-story-map.md)을 따른다. EC2 점검 161·163·164번 → 호스트 준비 165~167번 → 서버용 Compose·서비스 검증 168~178번이며 각 스토리의 선행 조건에 따른다.

- 작성 기준: 2026-10-22. 최초 실행 입력 기준 dev 5e44ab7, 당시 dev 0ac3cbe(115·116번 병합)에서 67번 입력 반영 상태 재확인. 통합 로컬 구성·사용자 검증 근거: [67번 MR !48](https://lab.ssafy.com/s15-final/S15P31C109/-/merge_requests/48), a425077.
- 기존 [infra README](../README.md)와 67번 검증 결과를 재사용한 명령 안내다. 업무 기능·SQL·AI 마이그레이션은 담당자 문서를 따른다.
- 이번 작업에서 컨테이너·빌드·재배포를 실행하지 않았다. 아래 기대 결과는 성공 시 판정 기준이며 새로운 실행 결과가 아니다.

- 최신 dev의 [서비스 인수 색인](../../docs/service-runtime-checklist.md)을 재사용한다. 67번 입력이 115번을 통해 dev에 반영돼 현재 dev에서도 AI·BE 명령을 사용할 수 있다. config --services로 현재 소스를 확인한다.

## 1. 실행 위치와 환경 선택

모든 명령은 저장소 최상위 폴더의 Git Bash 기준이다. 예: /c/KCW_SSAFY/자율/S15P31C109. Docker Desktop의 Linux 엔진이 실행 중이어야 한다. 먼저 현재 소스와 적용 가능한 서비스 이름을 확인한다.

```bash
git status --short --branch
git log -1 --oneline
docker version
docker compose -f ./infra/compose.local.yaml config --services
```

| 구성 | 적용 조건·용도 | 실행 가능 범위 |
| --- | --- | --- |
| [저장소 로컬 Compose](../compose.local.yaml) | 각 PC 로컬 검증, 67번 입력 반영 완료 | db·redis·ai·backend |
| 과거 dev 5e44ab7의 compose.local.yaml | AI·BE 추가 전 스냅샷으로 현재 dev와 구분 | db·redis만 있음 |
| MR !48의 compose.local.yaml | 현재 dev에 포함된 67번 원본 입력과 두 Dockerfile | db·redis·ai·backend. config --services에 네 이름이 나오는지 먼저 확인 |
| [서버 Compose](../deploy/README.md) | EC2 배치·검사·기동 절차 | DB·Redis·AI·BE, 실제 적용은 운영 안내 기준 |
| MR !48의 compose.prod.yaml | 과거 EC2 준비 파일, services:{} | 현재 실행 대상 아님 |
| 115번 CI 구성 | [MR !40](https://lab.ssafy.com/s15-final/S15P31C109/-/merge_requests/40)의 infra/ci/README.md 및 run.sh | 폐기되는 CI DB와 테스트. local을 CI 정리 명령으로 삭제하지 않음 |

현재 EC2 실행 안내는 [서버 Compose 운영 안내](../deploy/README.md)를 따른다. DB·Redis·AI·BE 구성, 구문 검사 및 기존 이미지 출처 확인이 기록돼 있다. 해당 기록은 최신 dev 이미지 기동, 공용 HTTPS 또는 자동 배포 성공을 뜻하지 않는다. 로컬 구성과 서버 구성은 섞지 않는다.

## 2. 필수 설정·연결

- DB·Redis 로컬 이미지·볼륨·보존 설정은 Compose와 [인수 문서](db-redis-runtime-handoff.md)를 재사용한다. 명세·정책 인수는 155·156·157번, 실제 서버 기동·복구는 169·177번이다. 로컬 테스트 DB 계정·인증 없는 Redis는 운영용이 아니다.
- !48은 Compose environment로 BE DB/Redis 연결과 AI DATABASE_URL·APP_ENV·APP_TIMEZONE을 주입한다. backend/api/.env를 수정해도 컨테이너에 자동 반영되는 구성이 아니다. .env를 이미지에 복사하지 않는다.
- 기본 호스트 접속: DB 127.0.0.1:5432, AI 127.0.0.1:8000, BE 127.0.0.1:8080. Redis는 로컬 호스트 127.0.0.1:6379와 Compose 내부 redis:6379로 구분하며, EC2에는 호스트 포트를 게시하지 않는다. 컨테이너 DB는 db:5432다.
- 포트 충돌 시 Git Bash에서 DB_PORT=15432, AI_PORT=18000, BACKEND_PORT=18080처럼 해당 명령 앞에 지정할 수 있다. 예시 값이며 팀 기본 포트를 변경하는 합의가 아니다. 아래 HTTP 확인 주소도 실제 게시 포트에 맞춘다. 각 후속 Compose 명령에도 같은 환경값을 유지한다.
- 실제 GMS/TTS/S3 키·Batch 실행·관리자 웹 산출물은 여기서 임의 설정하지 않는다. BE [실행 자료](../../backend/docs/local-db-setup.md), AI [README](../../ai-service/README.md)를 따른다.

## 3. 검사·빌드·실행

```bash
docker compose -f ./infra/compose.local.yaml config --quiet
```

성공하면 출력 없이 종료 코드 0. YAML 오류가 있으면 실행하지 말고 파일·행·들여쓰기부터 확인한다. config 전체 출력에는 설정값이 포함될 수 있으므로 비밀값을 가리고 전달한다.

DB·Redis만 선택 실행(현재 dev에서도 가능):

```bash
docker compose -f ./infra/compose.local.yaml up -d db redis
```

**이하 ai/backend 명령은 config --services에서 두 서비스가 확인되는 소스에서 실행한다.**

```bash
docker compose -f ./infra/compose.local.yaml build ai backend
docker compose -f ./infra/compose.local.yaml up -d db redis ai backend
```

성공 시 Built, Started/Running 등이 표시될 수 있다. 문구만으로 기능 성공이라 하지 않고 아래 상태·HTTP 응답까지 확인한다. BE Dockerfile은 -DskipTests package이므로 Built가 테스트 통과를 뜻하지 않는다.

## 4. 상태·로그·정상 판정

```bash
docker compose -f ./infra/compose.local.yaml ps
docker compose -f ./infra/compose.local.yaml logs --tail=100 db redis
```

현재 Compose 서비스 정의 확인 후 추가 확인:

```bash
docker compose -f ./infra/compose.local.yaml logs --tail=100 ai backend
curl -i http://127.0.0.1:8000/health
curl -i http://127.0.0.1:8000/health/db
curl -i http://127.0.0.1:8080/api/health
```

DB·Redis 확인(현재 dev에서도 가능):

```bash
docker compose -f ./infra/compose.local.yaml exec -T db psql -U peachtalk -d peachtalk -c 'SELECT current_database(), current_user();'
docker compose -f ./infra/compose.local.yaml exec -T redis redis-cli ping
```

| 확인 | 기대 결과·한계 | 기존 증거 |
| --- | --- | --- |
| ps | db·redis·ai healthy, backend Up. backend에는 Docker healthcheck가 없으므로 HTTP도 확인 | 67번 사용자 결과 |
| DB SQL | DB·사용자 peachtalk | 19일/67번 사용자 결과. 업무 테이블 정상 판정과 구분 |
| Redis ping | PONG | 19일/67번. BE 토큰 기능·클라이언트 연동 검증 아님 |
| AI /health | HTTP 200, status ok | 67번 사용자 결과 |
| AI /health/db | PostgreSQL 연결 확인. pgvector null·ai_schema false일 수 있으며 담당자 마이그레이션 미적용을 구분 | 기존 로컬 결과가 null/false. status ok만으로 AI 초기화 완료라 하지 않음 |
| BE /api/health | HTTP 200, status UP, 로그 Started PeachtalkApplication 및 DB/Flyway 오류 없음 | 이전 67번 결과. 최신 dev V1~V3 실행 성공을 증명하지 않음 |

## 5. 변경별 재적용 방법

| 변경 | 필요한 처리 | 구분 |
| --- | --- | --- |
| 변경 없이 같은 컨테이너 다시 시작 | restart 대상 서비스 | 단순 재기동 |
| AI/BE 소스·requirements/pom·Dockerfile | build 대상 서비스 후 up -d 대상 서비스 | 소스를 이미지에 복사하는 구성. restart만으로 새 코드 반영 안 됨 |
| Compose environment·포트 등 실행 설정 | config --quiet 후 up -d 대상 서비스 | restart는 변경된 환경변수를 반영하지 않음 |
| DB 이미지 메이저 버전·데이터 경로 | 이 안내로 변경하지 않음 | 데이터 호환·이관 절차 확인 필요. 155번 명세·157번 복구 절차 기준 |

예시(현재 로컬 Compose):

```bash
# 코드 변경 후 AI만 재빌드·재적용 — 이 조합은 새 실행 미검증
docker compose -f ./infra/compose.local.yaml build ai
docker compose -f ./infra/compose.local.yaml up -d ai
# 설정·코드 변경 없는 단순 재기동
docker compose -f ./infra/compose.local.yaml restart redis
```

재적용 후 4절 상태·로그·HTTP를 다시 확인한다. 초기 build/up와 DB·Redis restart는 기존 사용자 검증이 있으나 코드/환경변수 변경 후 재적용·AI/BE restart·stop/up 전체 조합은 이번에 실행하지 않았으므로 미검증이다. BE 시작 시 담당자 Flyway가 실행될 수 있어 이미지 되돌리기로 DB 변경까지 복구된다고 보장하지 않는다.

근거: [Compose restart](https://docs.docker.com/reference/cli/docker/compose/restart/), [Compose up](https://docs.docker.com/reference/cli/docker/compose/up/). up은 변경된 이미지/설정을 반영해 컨테이너를 재생성하고 마운트 볼륨은 유지한다.

## 6. 중지·재시작·정리와 데이터 보존

```bash
# 컨테이너·네트워크를 남기고 중지 — stop/up 조합 새 실행 미검증
docker compose -f ./infra/compose.local.yaml stop
# 같은 환경 설정으로 다시 실행
docker compose -f ./infra/compose.local.yaml up -d
# 컨테이너와 프로젝트 네트워크 정리, named volume 유지
docker compose -f ./infra/compose.local.yaml down
```

- 일반 종료는 down을 사용한다. down -v는 DB·Redis named volume까지 삭제하므로 일반 종료에 사용하지 않는다. prune·volume rm·--remove-orphans를 일괄 정리 명령으로 추가하지 않는다.
- peachtalk-local과 과거 infra 프로젝트는 별개다. 프로젝트 이름 변경 시 기존 데이터가 자동 이전되지 않으며 원래 볼륨이 남아 있어도 새 볼륨으로 접속할 수 있다.
- DB·Redis 정상 재시작 보존은 기존 검증됐으나 비정상 종료·백업 복구·서비스별 정책은 별도다. 컨테이너를 종료하면 휘발성 상태는 유지된다고 보장하지 않는다.
- 이미지는 down으로 삭제되지 않는다. 로그가 필요하면 정리 전에 확보한다. 기존 dev README의 down/보존 안내를 재사용하며 이번에는 삭제·종료를 실행하지 않았다.

## 7. 오류 확인·전달 기준

| 증상 | 먼저 확인할 것 |
| --- | --- |
| no such service ai/backend | 현재 브랜치·소스 SHA와 config --services. 과거 DB·Redis 전용 스냅샷과 현재 통합 파일 혼동 여부 |
| YAML validation/추가 속성 오류 | config 오류 위치·들여쓰기·저장 여부. 오류가 있는 상태에서 up 반복 금지 |
| Docker API 연결 실패 | docker version에 Server 출력 여부. 엔진/WSL 연결 문제와 앱 오류 구분 |
| 포트 충돌·HTTP 연결 실패 | ps의 실제 포트, 해당 서비스 로그, 컨테이너 기동 여부. Redis 호스트 비공개는 의도된 설정 |
| BE 시작·Flyway 실패 | backend 로그와 소스 SHA, DB 접속·기존 볼륨의 마이그레이션 상태. 업무 SQL 임의 수정·DB 볼륨 삭제로 해결하지 않음 |
| AI DB 상태 불완전 | /health/db와 담당자 Alembic 안내 대조. AI 담당자 산출물 없이 새 SQL 작성하지 않음 |

공유할 최소 정보: 발생 시각·소스 SHA·로컬/CI 등 환경·사용한 명령·서비스명·종료 코드·ps·오류 전후 로그. 토큰·비밀번호·접속 문자열·사용자 대화 등 민감 내용을 제거한다. DB·AI·BE 업무 오류는 담당자에게 해당 근거만 전달한다.

## 8. 완료 범위

Jira 68번 요구인 실행 위치·필수 설정·환경 선택·검사/빌드/실행/상태/로그/중지/재시작/정리·변경별 재적용·볼륨 영향·기대 결과·오류 확인을 기록했다. 실제 검증 결과와 미검증 절차를 구분했다. 새 컨테이너나 성능 실험은 추가하지 않았다. 서버별 실행 경로·실제 EC2 재배포는 서버 구성 확보 후 보완하며 로컬 문서 작성의 추가 완료 조건으로 요구하지 않는다.

팀 규칙에 따라 문서 리뷰·dev 병합 결과 확인 후 Jira 완료 처리한다. 이번에 dev 병합·Jira 상태 변경은 하지 않았다.

## Gmail SMTP 인계

운영 발송 계정, 2단계 인증·앱 비밀번호 인계, 기업 발송 계정 전환과 복구 절차는 [Gmail·SMTP 인수인계](gmail-smtp-handoff.md)를 따른다. 2026-11-12 실제 발신 주소·메일 수신 검증 결과와 미검증 범위를 구분해 기록했다.
