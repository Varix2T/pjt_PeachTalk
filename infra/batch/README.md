# Batch 구성·검증·운영 인수 [S15P31C109-173]

Batch만 별도 프로젝트로 실행하거나 현재 서비스 Compose에 병합할 수 있다.
API·AI·기억 워커·S3/TTS 설정 및 Jenkins 배포 정의는 이 구성에서 변경하지 않는다.
기본값은 fake 푸시·예약 비활성이며, 운영 예약 상태와 구분한다.

## 파일과 입력

- `../docker/batch/Dockerfile`: backend 컨텍스트의 common·batch 빌드.
- `../docker/batch/Dockerfile.dockerignore`: Maven 소스만 허용하며 로컬 환경·키·target 제외.
- `../compose.batch.yaml`: Batch 서비스 공통 정의. 외부 포트 없음.
- `compose.production.yaml`: 기존 외부 네트워크를 참조하는 별도 운영 프로젝트.
- `batch.properties.example`: DB·Redis 입력 예시. 실제 파일은 Git 밖 접근 제한 경로에 보관.
- `compose.validation.yaml`, `validation.env`, `local/batch.properties`: 공개된 로컬 검증값만 포함.

| 환경변수 | 기본값 / 의미 |
| --- | --- |
| BATCH_IMAGE | 필수. 검증한 불변 이미지 ID |
| BATCH_SECRETS_DIR | 필수. batch.properties 및 FCM용 fcm.json 전용 디렉터리 |
| BATCH_PUSH_CLIENT | fake. 실제 발송은 fcm |
| BATCH_SCAN_CRON | -. 정상 운영은 `0 0 * * * *` |
| BATCH_SEND_CRON | -. 정상 운영은 `0 * * * * *` |
| BATCH_DATA_NETWORK | peachtalk-prod_data (별도 운영 구성) |
| BATCH_APPLICATION_NETWORK | peachtalk-prod_application (별도 운영 구성) |

시간대는 Asia/Seoul이다. 공용 시크릿 폴더 전체를 마운트하지 않는다.
`SPRING_MAIN_KEEPALIVE=true`는 두 예약이 꺼진 비웹 프로세스가 exit 0으로 종료·재시작을 반복하지 않도록 한다.
예약 활성화와 별개이며 `spring.batch.job.enabled=false`도 @Scheduled를 끄지 않는다.
Batch 인스턴스는 1개를 유지한다. 스키마 초기화는 예약을 꺼도 기동 시 실행된다.

## 운영 적용

Compose의 `!reset`을 지원하는 버전을 사용한다(로컬 검증 버전 5.3.1).
기존 컨테이너·네트워크·DB 버전·권한과 실행 중 잡을 먼저 조회한다.
DB 백업을 확인하고, Batch 역할의 public 업무 테이블 접근 및 batch 스키마 소유/생성 권한을 확인한다.
현재 소스의 API 마이그레이션과 Batch 엔티티가 맞아야 한다. 최신 소스 이미지를 기존 V16 DB에 바로 올리지 않는다.

```sh
docker build -f infra/docker/batch/Dockerfile -t peachtalk-batch:<source-sha> backend
# 선택 파일에는 위 입력만 기록한다. 실제 비밀값은 전용 디렉터리에 둔다.
docker compose --env-file /secure/batch-selectors.env -p peachtalk-batch -f infra/compose.batch.yaml -f infra/batch/compose.production.yaml --profile batch config --quiet
docker compose --env-file /secure/batch-selectors.env -p peachtalk-batch -f infra/compose.batch.yaml -f infra/batch/compose.production.yaml --profile batch up -d --no-deps batch
```

별도 프로젝트에는 batch만 있으므로 API·AI·워커를 재생성하지 않는다. DB·Redis의 건강 상태는 배포 전에 별도로 확인한다.
현재 실제 운영 프로젝트가 별도 구성인지 병합 구성인지 먼저 확인하고 이중 기동하지 않는다.
기존 서비스에 병합하는 방식은 **서버의 현재 구성** 뒤에 compose.batch.yaml만 추가하고 `up -d --no-deps batch`로 제한한다.
오래된 저장소 base Compose로 운영 전체 up/down 또는 --remove-orphans를 실행하지 않는다.

최초에는 예약을 끈 채 기동·DB·Redis·AI·FCM과 단건 결과를 확인한다.
승인된 정상 운영 전환은 두 cron과 PUSH_CLIENT=fcm을 선택 파일에 넣고 batch만 재생성한다.
중지할 때는 두 cron을 `-`로 바꾸고, 기존 프로세스에 실행 중 잡이 없는지 확인한 뒤 적용한다.
실행 중 잡이 있으면 종료를 기다린다. 재생성으로 진행 중 발송을 강제로 끊지 않는다.
AI·워커·DB 배포와 겹치면 예약 중지·잡 종료 확인 → 교체·호환 검증 → 이전 예약 복원 순서를 조율한다.
복구는 그 시점에 보존한 Batch 이미지·선택값으로만 수행하며 public DB를 자동 되돌리지 않는다.

## 로컬 재현 (PowerShell)

운영이 아닌 Docker Desktop Linux 컨텍스트에서 실행한다. 다른 작업과 프로젝트 이름을 분리한다.

```powershell
function BatchLocal {
    docker compose --env-file infra/batch/validation.env -p peachtalk-batch-173-mr -f infra/compose.batch.yaml -f infra/batch/compose.validation.yaml @args
    if ($LASTEXITCODE -ne 0) { throw 'Batch validation failed' }
}
BatchLocal --profile batch --profile test config --quiet
docker build -f infra/docker/batch/Dockerfile -t peachtalk-batch:173-local-check backend
BatchLocal --profile test build api batch-tests
BatchLocal up -d --wait --wait-timeout 90 db redis
BatchLocal up -d --no-deps api
# API 기동 후 모든 Flyway 행의 success와 현재 소스의 최종 버전을 대조한다.
BatchLocal exec -T db psql -U batch_validation -d batch_validation -c 'SELECT version, success FROM flyway_schema_history ORDER BY installed_rank;'
BatchLocal up -d --no-deps batch
BatchLocal run --rm batch-tests
BatchLocal ps -a
BatchLocal exec -T db psql -U batch_validation -d batch_validation -c 'SELECT count(*) FROM batch.batch_job_execution;'
BatchLocal restart batch
# 재기동·상주·예약 비활성(잡 0건)을 확인한다.
BatchLocal stop -t 30 batch
BatchLocal --profile batch --profile test down
```

검증 DB·Redis는 tmpfs, 외부 포트·운영 볼륨 없음. 모든 외부 클라이언트는 fake다.
테스트 러너에만 Maven 다운로드 네트워크를 추가한다.

## 검증 근거와 한계

2026-11-10 초기 소스 171d99b(V16)의 로컬 검증: Batch 24개 테스트 통과,
Flyway V14~16·Batch 메타 테이블 6개·10분 상주·유휴 재시작·종료 143·잡 0건 확인.
후속 운영에는 API와 같은 ebd4ecb Batch를 별도 프로젝트로 적용했다.
DB 권한·백업·FCM 초기화와 실제 AI 생성/저장/푸시, APK v8의 앱 종료 상태 수신·탭 이동을 확인했다.
자동 예약도 활성화했고 최초 수동 스캔 8건 후 자동 발송 잡 COMPLETED(8건 SKIPPED)를 확인했다.
이 기록은 **해당 버전**의 결과이며 최신 이미지 호환성 또는 중복·실행 중 종료·재실행 검증 완료를 뜻하지 않는다(174번).

현재 MR은 구성을 정식 소스로 반영하는 단계다. 운영 서버를 재배포하지 않는다.
목표 흐름은 로컬 → MR/dev → 웹훅 → Jenkins 검증·빌드 → 이미지 → EC2다.
Batch 자동 빌드·배포 연결과 GitLab/Jenkins 결과·Mattermost 실제 수신 확인은 별도 후속 작업이다.
HTTPS → 호스트 Nginx → API 경로는 유지한다.

정식 MR 재검증 기준 b372a7e: Compose 5.3.1에서 두 구성 문법 검사,
별도 구성에 batch만 존재·외부 네트워크·공개 포트 없음, 병합 시 기존 서비스 정의 동일,
필수 입력 누락 거절을 확인했다. 최신 API·Batch·테스트 이미지 빌드와 Batch 전체 테스트 통과,
로컬 Flyway V18 적용·Batch 기동/유휴 재시작·재시작 횟수 0·잡 실행 0건을 확인했다.
운영 서버·공유 작업 폴더·장기기억/S3 설정은 이 MR 준비에서 변경하지 않았다.
