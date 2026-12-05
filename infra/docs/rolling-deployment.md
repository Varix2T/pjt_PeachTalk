# API·AI 무중단 전환과 배포 커밋 고정

관련 작업: S15P31C109-400. 기존 `peachtalk-dev-ci`와 `peachtalk-ec2-ci`를 사용한다. master 병합은 별도 후속 작업이다.

## 실행 흐름

`GitLab dev push/merge → dev-ci 테스트·이미지·관리자 웹 빌드 → ec2-ci 대기열 → 원본 산출물 고정 → SSH 승인 검사 → API·AI 후보 선기동 → Nginx 전환 → 관리자 웹 교체`

사용자 요청은 `HTTPS → Nginx → 현재 API 슬롯 → 해당 AI 슬롯 → 기존 DB·Redis`로 전달한다. Jenkins는 EC2의 127.0.0.1:18082를 유지한다.

| 항목 | 기존 | 변경 후 |
|---|---|---|
| 새 dev 반영 | 배포 중 다시 dev HEAD를 비교하여 기존 배포가 실패할 수 있음 | 시작 시 한 번 입장 검사. 허용한 소스 SHA·빌드 번호·이미지 ID·웹 파일 해시로 끝까지 실행 |
| 배포 코드 | 앱 커밋 checkout으로 검토 중인 배포 코드까지 교체될 수 있음 | 배포 코드 checkout과 앱 산출물 SHA를 분리 |
| 동시 배포 | 새 요청과 기존 실행의 소스 판단이 충돌 | 기존 실행을 중단하지 않고 대기. 시작 전 이미 뒤처진 후보는 SKIPPED_STALE 기록 |
| GitLab 결과 | 산출물 복사·검사 전에 실패하면 원본 커밋 결과가 누락될 수 있음 | 원본 CI의 source-sha.txt를 먼저 확인하고 이후 검사를 해당 커밋의 상태 보고 안에서 실행 |
| API·AI 교체 | 기존 컨테이너를 먼저 중지 | 후보를 준비하고 헬스·DB 버전을 확인한 뒤 Nginx 전달 대상을 변경 |
| 워커 종료 | 정지 시간 초과 시 강제 종료 가능 | 현재 작업 완료 후 종료. 최초 구형 워커는 모두 일시 정지한 뒤 DB의 실행 중 작업이 없을 때만 인계 |
| 전환 실패 | 운영 복구 판단이 별도 필요 | 이전 API·AI, Nginx, 워커·Batch 설정 복구. DB를 자동으로 과거 백업으로 덮어쓰지 않음 |

## 저장소에서 확인할 파일

- `Jenkinsfile.admin-deploy`: 기존 ec2-ci의 트리거, 대기열, 원본 커밋 상태 보고, 산출물 고정.
- `infra/ci/deploy_admin.py`: 입장 검사, 관리자 웹 산출물 검증·교체.
- `infra/ci/service_deploy.sh`: 고정된 파일 묶음을 기존 SSH Credentials로 전달.
- `infra/ci/release_gate.py`: 허용된 7개 스크립트의 바이트 해시 검사, 고정된 check/deploy 명령만 실행.
- `infra/ci/rolling_services.py`: 실제 실행 중인 Compose를 읽어 비공개 릴리스 설정 생성, 백업·기동·전환·복구.
- `infra/ci/graceful_memory_worker.py`: 다음 작업을 새로 받지 않고 진행 중인 작업을 마무리하는 워커 실행기.
- `infra/ci/switch_api_upstream.py`: 후보 상태 확인 후 Nginx 설정 검사·재적용, 실패 시 원본 복원.

`.gitattributes`로 배포 스크립트를 LF로 고정한다. Windows·Linux 간 줄바꿈만 달라져 SSH 승인 해시가 실패하는 것을 막는다.

## 운영 파일과 보존 범위

`infra/compose.prod.yaml`은 서비스 기본 설정이다. 무중단 전환은 실행 중인 컨테이너의 Compose 출처를 읽고, root 전용 릴리스 디렉터리에 실행 당시의 설정을 고정한다. 비밀값이 포함될 수 있는 렌더링 결과·DB 백업은 Git/Jenkins 공개 산출물에 넣지 않는다.

설치된 게이트의 root 전용 `runtime.json`이 초기 컨테이너 이름·DB·워커 수·슬롯 포트·Nginx include·잠금 경로를 지정한다. `runtime-verification.json`은 격리 시험 대상이며 운영 경로와 분리한다. 호출자가 전달한 파일로 이 경로를 바꿀 수 없다.

2026-11-13 검증을 마친 `peachtalk-release-pin-verification`은 자동 트리거를 해제하고 비활성화했다. EC2의 검증용 Nginx·중계·컨테이너·네트워크는 삭제했다. 같은 호스트에서 Nginx 포트만 분리하면 기본 임시 디렉터리가 공유되므로 운영 호스트에서 이 검증 환경을 다시 만들지 않는다. 운영은 기존 Nginx 하나와 `dev-ci → ec2-ci` 흐름을 사용한다.

운영 슬롯은 loopback 포트 18084/18085를 사용한다. 외부 포트를 새로 열지 않는다. DB·Redis·Jenkins 컨테이너와 데이터 볼륨은 교체하지 않는다. 이전 API·AI 컨테이너는 복구용으로 정지 보관한다.

HTTP 슬롯 두 개에서 결제 예약 작업이 중복 실행되지 않도록 두 슬롯의 갱신·첫 결제 복구 예약 작업을 끈다. 기존 예약 설정은 외부 포트 없는 단일 `api-maintenance` 컨테이너가 이어받는다. 기존 API를 종료한 뒤 이 컨테이너를 시작한다. 이후 예약 작업을 추가할 때도 슬롯 중복 실행 여부를 검토해야 한다.

전환 후에는 `active.json`과 해당 릴리스의 `pair.json`, `worker.json`, `batch.json`, `maintenance.json`이 실제 실행 상태의 근거다. 예전 단일 API 구성으로 `compose up` 또는 구형 수동 배포를 실행하면 이 상태와 충돌할 수 있으므로, 일반 배포는 기존 ec2-ci의 새 경로로 통일한다.

## DB 변경과 복구 제한

현재 Flyway·Alembic 버전과 후보 이미지가 같으면 일반 전환을 허용한다. 새 마이그레이션이 있으면 현재 DB 이력·정확한 이미지 ID에 맞춘 구·신 버전 호환 및 복구 시험 근거를 root 전용 승인 파일에 등록해야 한다. 승인되지 않은 스키마 변경은 API를 정지하기 전에 거부한다.

각 배포는 읽기 전용 pg_dump 백업, 해시, pg_restore 목록 검사를 수행한다. 실패 시 DB 데이터를 자동 복원하지 않는다. 서비스 복구마저 실패하면 `pending.json`과 비공개 `result.json`을 보존하고 후속 배포를 막는다. 원인을 확인하기 전 pending 파일만 지우면 안 된다.

## 검증 근거와 한계

- 기존 검증 잡 #12, LF 파일로 재검증한 #13: 성공. 실제 Jenkins SSH Credentials로 격리 Spring·FastAPI 전환, 로그인·채팅 HTTP 200, 변조 파일 거부 확인.
- 회귀 테스트 49개 통과. 별도 실패 주입에서 Nginx 검사 실패 후 이전 API·AI 복구 확인.
- 진행 중 워커 작업은 DONE, 다음 작업은 QUEUED를 유지하고 프로세스 정상 종료 확인.
- 별도 연속 로그인 측정은 정상 전환 52건·실패 복구 29건에서 오류 0건. 채팅은 전환 후 실제 Spring→FastAPI 경로를 확인했으며, 이 두 수치를 연속 채팅 부하 시험으로 해석하지 않는다.
- 격리 환경의 모델·가드레일 응답은 시험용 서버를 사용했다. 운영 대화 데이터나 GMS 호출을 사용한 품질 시험이 아니다.

현재 코드 설치와 운영 적용 여부·빌드 번호·배포 시간은 `infra/Infra_dev_log/2026-11-13.md`의 최신 기록을 확인한다. 검증 잡 성공만으로 운영 적용 완료를 판단하지 않는다.
