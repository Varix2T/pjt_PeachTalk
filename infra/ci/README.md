# Jenkins 검증 파이프라인

작성·검증 이력: [MR !40](https://lab.ssafy.com/s15-final/S15P31C109/-/merge_requests/40). 당시 동기화 dev: 29f2b08 (최초 작성 기준 6a824ed), 아키텍처 v3. 설계는 [114번 문서](../docs/cicd-pipeline-design.md)를 따른다.

## 현재 dev의 CI 경로 — 2026-11-05

- backend는 Maven 멀티모듈이다. Maven Wrapper는 backend에서 실행하고 API의 Surefire XML은 backend/api/target/surefire-reports/에 생성된다. run.sh는 이 경로를 검사한다.
- 별도 수정 항목: Jenkinsfile의 junit 수집과 archiveArtifacts는 아직 backend/target/surefire-reports/를 참조한다. 두 경로를 별도 코드 변경으로 맞추고, 실제 Jenkins 실행에서 BE XML 수집·보관을 확인한다. 이 문서 변경에는 Jenkinsfile을 포함하지 않는다.
- [EC2 Jenkins 이미지 출처 기록](../deploy/README.md)은 수동 CI 빌드 3의 검증이다. 아래 WSL 이력과 별개이며 최신 dev CI·웹훅·자동 배포 성공을 의미하지 않는다.

## 현재 구현 범위

`Checkout → 환경·Compose 검사 → 격리된 DB·Redis → BE 테스트 → AI 테스트 → 선택적 이미지 빌드`를 Jenkins stage로 표시한다.
JUnit 결과와 소스 SHA를 보관하고 성공·실패·취소 후 이 빌드의 CI 프로젝트만 정리한다.
152번의 Batch 실행 자료 인수를 기다리더라도 메인 API·AI 검증은 준비할 수 있다. 현재 인수·서버 작업 경계는 [Jira 스토리 참조 기준](../docs/jira-story-map.md)을 따른다.

2026-10-26 확인: 115·116번은 Jira 완료 상태다. 아래 날짜별 실행 수치·검증 방법은 당시 소스 기준으로 보존한다. 현재 Jenkinsfile의 수동 결과 보고는 116번 문서, 실제 웹훅은 179~182번에서 구분해 확인한다.

2026-10-21 로컬 WSL Jenkins #1에서 성공 경로를 검증했다. 상세 결과와 남은 검증은 아래 실제 잡 검증 결과를 참고한다.
115번 최초 소스에는 GitLab 결과 보고가 없었으며, 현재 dev에는 116번의 수동 상태·실행 링크 보고가 포함돼 있다. [연결 검증 문서](../docs/gitlab-jenkins-connection.md)의 실제 증거와 한계를 따른다.
이미지 push·EC2 배포·운영 자격증명 주입·Batch 실행은 115번 범위가 아니다. 이미지 빌드 포함 실제 검증 결과는 아래에 보존하며 완료된 115번을 다시 대기로 돌리지 않는다.

## 에이전트 준비 조건

- `peachtalk-ci` 라벨의 전용 native Linux 에이전트. Java 21, Python 3.11.9(venv/pip 포함), Bash·Git·sha256sum·awk.
- 같은 호스트의 Linux Docker Engine(unix socket), Compose v2의 `up --wait --wait-timeout` 지원.
- 에이전트와 Docker가 같은 loopback을 사용해야 한다. 원격 daemon/소켓만 공유한 컨테이너형 에이전트는 현재 구성에서 지원하지 않는다.
- Pipeline Declarative·Git·JUnit 및 사용하는 SCM 잡 플러그인. `checkout scm`을 위해 Pipeline from SCM/Multibranch 설정이 필요하다.
- Maven Wrapper 배포본·Python 패키지·컨테이너 레지스트리에 접근 가능한 네트워크.
- 운영/개발 계정·API 키·실제 .env를 두지 않는다. 신뢰하지 않는 MR 코드를 Docker 권한이 있는 공용 에이전트에 실행하지 않는다. 초기에는 팀 내부 신뢰된 브랜치만 수동 검증한다.

`deleteDir()`는 Jenkins가 할당한 해당 잡 workspace만 초기화한다. 운영 데이터나 수동 작업 파일을 Jenkins workspace에 보관하지 않는다.
소스는 `checkout scm`이 선택한 커밋을 사용하고 `.ci-state/source-sha.txt`에 기록한다. 중간에 dev 최신 HEAD를 다시 체크아웃하지 않는다.
`disableConcurrentBuilds()`는 이 잡의 동시 실행만 막는다. 실제 환경 배포 직렬화는 배포 구현 때 별도로 구성한다.

## 테스트 DB와 초기화

[CI Compose](compose.yaml)는 local/prod와 독립 실행한다. 프로젝트는 Jenkins URL·잡 이름·빌드 번호의 해시로 구분하며 고정 container_name이나 공유 named volume을 사용하지 않는다.
DB·Redis PC 접속 포트는 loopback의 임의 빈 포트로 할당한다. 스크립트가 실제 포트를 조회하므로 개발용 5432·6379와 충돌하지 않는다.
DB 데이터는 tmpfs이며 종료 시 폐기된다. 비밀번호는 CI에서만 쓰는 공개 테스트 값이다.

- BE: 담당자 설정대로 테스트 컨텍스트 시작 시 Flyway 실행. public 소유 SQL은 수정하지 않는다. 현재 저장소의 담당자 제공 마이그레이션을 사용하며, 과거 V1~V3 검증을 이후 SQL 전체의 적용 성공으로 해석하지 않는다.
- AI: 기존 담당자 Alembic 명령을 **폐기되는 CI DB에만** 적용한 뒤 pytest 실행. 개발·공용 DB에는 적용하지 않는다. SQL·테스트를 새로 만들거나 수정하지 않는다.
- Redis PING은 CI 서버 준비 확인이며 Spring Redis 클라이언트·토큰 업무 로직 성공을 뜻하지 않는다.
- pytest가 skip한 테스트는 Jenkins 보고서에서 그대로 확인한다. 보고서 생성 자체가 전체 기능 통합 성공을 뜻하지 않는다.

## 서비스 이미지 빌드 입력과 사용 방법

67번 a425077 입력은 현재 dev에 반영됐고 이미지 빌드 포함 실제 잡 SUCCESS는 아래 2026-10-22 결과에 기록돼 있다. 과거 입력 대기는 해소됐다.

기본 `BUILD_SERVICE_IMAGES=false`. 사용자가 활성화하면 `infra/docker/ai/Dockerfile`, `infra/docker/backend/Dockerfile` 및 local Compose의 `ai`·`backend` build 정의가 있어야 한다. 없으면 실패하며 성공으로 건너뛰지 않는다.
Compose 서비스 이름·build 경로가 변경되면 검증·빌드 대상을 함께 맞춘다. 별도 docker build/run 대신 Compose build를 재사용한다.
현재 SHA는 기록하지만 레지스트리용 SHA 태그·digest와 push 권한은 이미지 저장소 확정 후 구현한다.

## 실제 검증 순서

1. Jenkins 환경 확보 후 Declarative linter에서 Jenkinsfile 검증. 전용 에이전트에서 수동 실행한다.
2. BE/AI 결과·skip 목록·source SHA가 기대한 커밋과 일치하는지 확인한다.
3. 테스트 실패 시 후속 이미지 단계가 실행되지 않고, 종료 시 CI 컨테이너가 정리되는지 확인한다.
4. 서로 다른 빌드·로컬 DB의 포트/프로젝트가 분리되는지 확인한다. 중단·daemon 장애로 정리가 실패하면 `.ci-state/ci-services.txt`와 정확한 CI 프로젝트를 확인해 관리자가 정리한다.
5. 이미지 검증 시 BUILD_SERVICE_IMAGES=true로 실행하고 실제 빌드 단계·이미지 ID·종료 결과를 확인한다. 기존 입력은 이미 반영돼 있으며 매 실행의 성공은 해당 실행 결과로 판단한다.

Bash 문법·Compose 구성 검사·소스 대조에 더해 Jenkins 실제 잡 성공 경로를 확인했다. 별도 Declarative linter는 실행하지 않았다. 실패·정상 Abort 검증은 아래 2026-10-22 결과를 참고한다.

공식 근거: [Jenkins Pipeline 문법](https://www.jenkins.io/doc/book/pipeline/syntax/), [JUnit 결과](https://www.jenkins.io/doc/pipeline/steps/junit/), [Compose up](https://docs.docker.com/reference/cli/docker/compose/up/).

## 아키텍처 v3 적용 (2026-10-21)

- public은 Spring·Batch, ai는 FastAPI만 읽고 쓴다. FastAPI가 public을 조회하는 테스트·설정을 인프라에서 추가하지 않는다. 페르소나·대화 이력은 메인 API 요청으로 전달한다.
- CI는 임시 DB의 공통 테스트 계정으로 담당자 테스트를 실행한다. 이 테스트 성공은 서비스별 DB 계정 권한·스키마 접근 차단 검증을 의미하지 않는다. 서버용 권한은 별도 설정·검증한다.
- AI 입력·출력 안전성과 차단 판단은 FastAPI, 이용 정책·메시지 상태 저장은 Spring 책임이다. 해당 업무 테스트는 담당자 산출물을 사용한다.
- 현재 채팅 흐름에서 TTS·S3는 후속이다. 단위·DB 테스트 단계에 실제 GMS·TTS·S3 키를 요구하거나 제공하지 않는다. 향후 외부 연동 테스트는 별도 자격증명·격리 조건을 확보한 뒤 구성한다.
- 기억 추출·저장은 응답 후 비동기다. /health와 단일 채팅 응답만으로 비동기 처리 완료를 주장하지 않는다. 기능 완료 검증은 담당자 테스트로 확인한다.
- 별도 Batch 실행 정보는 계속 인수 대기다. Jenkins 테스트 준비 때문에 실행 방식을 임의 구현하지 않는다.


## WSL 수동 검증 결과 (2026-10-21)

사용자 실행으로 preflight, CI DB·Redis 준비, BE BUILD SUCCESS, AI pytest passed 및 cleanup을 확인했다. Python 실행 바로가기 경로로 venv를 생성할 때 ensurepip가 실패하여, 실제 설치 경로를 해석한 Python으로 생성하도록 수정했다. uv 설치 자체는 CI 필수 조건이 아니다. 이후 Jenkins 잡·리포트 수집·Stages 검증 결과는 아래에 기록한다. 실패 경로는 아래 후속 검증에 기록하며 이미지 빌드는 아직 검증 전이다.

## Jenkins 실제 잡 검증 결과 (2026-10-21)

- 사용자 제공 Jenkins #1 콘솔·Test Result·Stages 기준, 실행 커밋 b2a6078에서 Finished: SUCCESS.
- 환경 확인 → 격리 DB·Redis Healthy → BE 2개 통과 → AI Alembic 0002 및 63개 통과 → 이미지 조건부 건너뜀 → Post Actions 정리 순으로 실행했다.
- JUnit 화면 총 65개, 실패·건너뜀 0개. 결과 수집·산출물 보관 로그 및 Stages 단계 표시를 확인했다. 이미지 단계만 회색 건너뜀으로 표시됐다.
- CI 컨테이너 2개와 네트워크 삭제 완료. 성공 경로의 정리를 검증한 것이며 실패·중단 경로까지 검증한 것은 아니다.
- 로컬 Built-In Node 검증이며 운영용 에이전트 분리 검증이 아니다. 원격 GitLab의 115번 브랜치를 Jenkins 전용 workspace에 체크아웃했다.
- 이후 실패·정상 Abort 검증은 아래에 기록한다. 당시 남은 이미지 빌드 확인은 아래 2026-10-22 결과에서 완료로 갱신했다. GitLab 상태 보고·실행 링크 연결은 116번, 실제 서버 배포는 EC2 확보 후 별도 수행한다.

## 실패·정상 Abort 경로 검증 (2026-10-22 기록)

사용자가 #1 Replay에서만 검증용 코드를 넣어 실행했다. 저장소 Jenkinsfile에는 넣지 않았다.

| 시나리오 | 사용자 확인 결과 |
| --- | --- |
| DB 준비 직후 error() | Finished: FAILURE, BE·AI 건너뜀, CI 컨테이너·네트워크 정리 |
| DB 준비 직후 sleep 중 Jenkins 중지 버튼 1회 | Finished: ABORTED, BE·AI 미실행, CI 컨테이너·네트워크 정리 |

이는 정상적인 Jenkins 예외·사용자 Abort에서 후속 테스트 중단과 post always 정리를 확인한 것이다. 실행 중인 테스트 프로세스 중단, 강제 프로세스 종료·daemon 장애·호스트 종료까지 검증한 것은 아니다. 빌드 번호·전체 콘솔은 미수령이며 사용자 보고를 근거로 기록한다.

이 시점의 남은 항목은 아래 최신 입력 통합·실제 검증 결과에서 갱신한다. GitLab 결과·실행 링크 연결은 116번이며 EC2 배포는 별도 후속이다.

## 당시 이미지 입력 통합·검증 절차 (MR !40, 2026-10-22)

- 115번 브랜치에 최신 dev 29f2b08과 67번 a425077의 Dockerfile·ignore·local Compose를 통합했다. 원본 67번 브랜치는 변경하지 않았다. 116번 결과 보고 코드는 포함하지 않는다.
- 아래는 당시 검증 설정이며 현재 잡의 브랜치를 되돌리는 지시가 아니다. 당시 고정 115번 잡의 SCM Branch Specifier는 */chore/S15P31C109-115-jenkins-pipeline, Script Path는 Jenkinsfile로 유지한다. 이후 수동 결과 보고 검증에서는 같은 잡을 재사용하고 116번 브랜치로 변경했다. 현재 설정은 [연결 문서](../docs/gitlab-jenkins-connection.md)를 따른다.
- Configure에서 GitLab connection을 선택했더라도 기존 115번 Jenkinsfile에는 결과 보고 step이 없다. 이 검증의 목적은 테스트·이미지 빌드다.
- Build with Parameters에서 BUILD_SERVICE_IMAGES=true를 선택해 실행한다. 이미지 push·EC2 배포·운영 자격증명 주입은 하지 않는다.
- 최초 파라미터가 보이지 않으면 현재 소스로 수동 빌드 1회 후 잡을 새로고침해 파라미터를 확인한다. 이 실행이 false였으면 이미지 검증 완료로 기록하지 않는다.
- 확인: 실제 Checkout SHA가 최신 115번 push 커밋과 일치 → BE/AI 테스트 결과 → Service image build 단계 실행 → .ci-state/images.txt에 CI 프로젝트별 ai/backend 이미지 ID → Finished: SUCCESS → CI 컨테이너·네트워크 정리.
- 이미지는 build가 끝나도 Docker에 남는다. 기존 cleanup은 테스트 컨테이너·네트워크 정리이며 이미지 삭제가 아니다. 전역 prune을 추가하지 않는다.
- 최신 SQL·예외 처리 테스트가 추가돼 과거 BE 2/AI 63개를 새 실행의 고정 정답으로 사용하지 않는다. 실제 JUnit 수치·skip·실패를 기록한다. 아래 실제 잡 결과에서 사용자 확인 내용을 기록한다.
- 실패하면 소스 SHA·실패 stage·오류 전후 콘솔·cleanup 결과를 확인하고 업무 SQL/테스트를 인프라에서 임의 수정하지 않는다.

## 이미지 빌드 포함 실제 잡 결과 (2026-10-22)

- 채원 확인: 모든 테스트 통과, 콘솔 마지막 Finished: SUCCESS, Service image build 단계가 건너뛰지 않고 실행됨.
- 검증 대상으로 안내한 소스는 41d028e다. 실제 Checkout SHA·빌드 번호·전체 콘솔·테스트 개수·개별 이미지 ID는 전달받지 않아 임의 기입하지 않는다.
- run.sh images는 AI·BE Compose build와 이미지 inspect 성공을 요구하고 images.txt를 남기도록 구현돼 있다. 따라서 사용자 보고 기준 이미지 빌드 포함 잡 성공으로 기록한다. 실제 이미지 ID 원문을 직접 검토했다는 의미는 아니다.
- 이번 실행의 정리 콘솔은 직접 수령하지 않았다. 기존 성공·실패·정상 Abort의 정리 검증과 이번 전체 잡 SUCCESS를 구분해 보관한다.
- 이전에 남아 있던 최신 dev 동기화·67번 입력 통합은 완료했고, 사용자 확인으로 이미지 단계 실행·전체 성공도 확보했다. Jira 115번의 Jenkinsfile·안내·가능한 정적 검사·실제 검증/빌드 결과 기록 기준을 충족하는 것으로 판단한다.
- 추가 성능 실험·강제 종료·EC2 배포·GitLab 웹훅 검증을 115번의 새 완료 조건으로 요구하지 않는다. 결과 보고·트리거 검증은 116번이다.
- 위 내용은 당시 MR !40 검증 기록이다. 이후 MR은 병합됐고 115번은 완료 상태다. 현재 후속 웹훅 검증은 179~182번이며 완료된 CI 작업을 다시 대기로 두지 않는다.
