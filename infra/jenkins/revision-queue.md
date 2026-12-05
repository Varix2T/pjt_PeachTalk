# dev-ci 연속 병합 요청 보존 (S15P31C109-160)

## 원인과 수정

GitLab 플러그인의 BranchQueueAction은 같은 브랜치의 대기 요청을 합친다. 기존 dev-ci #125에는 실행 원인이 두 개 있었지만 실제 CauseData.after는 둘 다 이전 커밋이었다. 합쳐진 뒤 원인 목록을 읽거나 quiet period만 줄이는 것으로 모든 커밋을 복구할 수 없다.

`init.groovy.d/dev-ci-revision-queue.groovy`는 Jenkins QueueDecisionHandler 확장 지점에서 대기열 중복 비교 **전**에 `GITLAB_QUEUE_SHA` 파라미터를 넣는다. Jenkins 기본 ParametersAction은 파라미터가 다르면 별도 대기 항목을 만든다. 따라서 서로 다른 커밋은 분리되고, 같은 커밋·같은 옵션의 대기 중 중복 요청만 합쳐진다. 이미 완료된 커밋의 재전송을 영구적으로 중복 제거하는 기능은 아니다.

범위는 정확히 `peachtalk-dev-ci`에 들어온 GitLab 실행 원인이다. 기존 웹훅 주소·인증·브랜치 필터·SCM 이벤트 SHA checkout을 유지한다. 수동 실행, ec2-ci, 백엔드 배포, APK·워커 설정은 바꾸지 않는다. 기존 빌드 옵션은 보존한다. 파이프라인은 웹훅 SHA·대기열 SHA·checkout SHA를 대조하여 훅 미적용을 감지한다.

모든 커밋의 검사는 순차 실행한다. 그 사이 최신 dev가 바뀌면 이전 커밋의 ec2-ci 배포는 기존 SHA 보호 검사에서 중단될 수 있다. **최신 dev의 검사가 성공했을 때 그 산출물이 운영에 반영되는 것**이 배포 기준이다. 테스트 실패 커밋까지 배포하거나 최신 운영을 과거 커밋으로 되돌리는 변경은 아니다.

## 적용

1. MR 검토·병합 후 훅을 Jenkins 볼륨의 `/var/jenkins_home/init.groovy.d/dev-ci-revision-queue.groovy`에 설치한다. 기존 파일이 있으면 먼저 백업한다. 저장소 파일과 설치 파일의 SHA-256을 대조한다.
2. 재시작 없이 적용하려면 인증된 관리자 Script Console에서 해당 설치 파일을 pluginManager.uberClassLoader의 GroovyShell로 실행한다. 다음 Jenkins 시작에도 같은 파일이 다시 등록한다. 운영 잡 전체 설정·보안 설정을 덮어쓰지 않는다.
3. `Queue.QueueDecisionHandler.all()`에서 동일 클래스가 정확히 하나 등록됐는지 확인한다. 재실행 시 기존 동일 클래스 등록을 교체한다. 대기열에는 Jenkins 내장 파라미터 클래스만 저장하므로 동적 Groovy 클래스의 직렬화에 의존하지 않는다.
4. 새 Jenkinsfile이 웹훅 실행에서 빈 대기열 SHA를 거절하므로, 병합 직후 훅 설치보다 먼저 시작한 빌드가 있다면 설치 후 해당 이벤트를 재전송한다. 이미 접수돼 합쳐진 과거 대기 항목은 소급 복구하지 않는다.
5. 서로 다른 dev 커밋 이벤트를 연속 재전송해 커밋별 dev-ci 빌드·파라미터·checkout SHA를 확인한다. 최신 커밋의 SUCCESS 이후 ec2-ci 자동 실행, 동일 tar 해시, DEPLOY_PASSED와 운영 링크를 확인한다. 진행 중 다른 병합이 생기면 그 최신 커밋을 최종 대상으로 추적한다.

## 시험과 한계

`test_revision_queue.groovy`는 Script Console에서 훅 소스를 `hookSource` 바인딩으로 받아 하나의 격리 잡을 만든다. 운영 훅은 등록하지 않는다. 기존 실패 때의 서로 다른 실제 GitLab 원인(#125와 #126)을 사용해 기존 대기열 병합을 재현하고, 수정 후 분리·동일 SHA 중복 처리·수동/다른 잡 무변경을 검증한다. 시험 잡은 checkout·셸·인증정보·배포 없이 각 실행의 SHA를 확인한다. 기존 시험 잡이 있으면 덮어쓰지 않고 중단한다.

문법·격리 대기열 시험과 운영 전체 검사·자동 배포 성공은 별도로 기록한다. 이 수정은 Jenkins가 수신한 요청의 합침 문제를 해결한다. 네트워크 장애로 아예 도착하지 않은 웹훅, 잘못된 Jenkinsfile, 테스트 실패까지 복구하거나 성공으로 바꾸지 않는다.

## 중단·복구

문제 발생 시 새 웹훅 유입을 잠시 보류하고 이 훅 클래스만 확장 목록에서 제거한다. 설치 파일도 백업 경로로 옮겨 다음 시작 시 재등록을 막는다. 새 Jenkinsfile의 대기열 SHA 검사가 있기 때문에 훅을 제거한 상태의 웹훅 빌드는 실패로 차단된다. 이전 Jenkinsfile로 복구하는 MR 또는 훅 재적용으로 복구하며, 해당 기간의 최신 이벤트는 복구 후 재전송한다. 다른 확장·전체 큐를 삭제하거나 Jenkins 인증을 완화하지 않는다.
