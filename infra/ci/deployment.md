# 운영 백엔드 배포 검증

기존 자동 CI의 Jenkinsfile과 잡은 그대로 사용한다. 전용 배포 잡에서는 `infra/ci/Jenkinsfile.deploy`를 선택한다. 기본 `DEPLOY=false`로 운영 DB 검사부터 수행한다.

흐름은 GitLab dev → 기존 자동 CI 테스트/이미지 빌드 → 검증된 이미지 ID와 소스 SHA 선택 → 배포 검사 → 명시적 배포 → Flyway 이력·실행 이미지·내부/외부 헬스 확인이다. 사용자 요청은 HTTPS → Nginx → backend로 들어간다.

## Jenkins 준비

- 실행 에이전트는 기존 `peachtalk-ci`다.
- `peachtalk-ec2-deploy-ssh`는 SSH Username with private key Credentials로 등록한다. 사용자명은 ubuntu이며 키는 승인된 팀 키를 비공개 등록한다.
- `peachtalk-ec2-known-hosts`는 확인된 EC2 호스트 키의 known_hosts 파일을 Secret file Credentials로 등록한다. 호스트 키 검증을 끄지 않는다.
- 기존 `gitlab-peachtalk-status` 연결을 사용하며, 배포 대상 SOURCE_SHA에 검사/배포 전용 상태와 Jenkins 링크를 보고한다.
- BACKEND_IMAGE에는 태그 대신 sha256 전체 ID를, SOURCE_SHA에는 해당 이미지 revision 라벨과 일치하는 40자리 SHA를 넣는다.
- 이 파일 작성만으로 전용 잡이나 Credentials가 등록되지는 않는다. 등록 후 DEPLOY=false 실행이 성공한 다음 실제 배포를 진행한다. 운영 배포 전용 잡에는 push 웹훅을 연결하지 않는다.

## 검사와 배포

`deploy_backend.py`는 EC2의 ubuntu 사용자로 실행한다. 기존 운영 Compose 라벨에서 설정 선택 파일과 출처를 확인한다. 표준 UTF-8 버전 SQL의 이미지 내 체크섬과 운영 public.flyway_schema_history를 비교한다. 실패 이력·삭제/변경된 SQL·운영보다 낮은 버전·중간 버전 누락은 실패한다. BASELINE·Repeatable·치환 SQL 등 지원 범위 밖 이력은 자동 통과시키지 않는다.

check 모드는 운영 DB를 읽기 전용으로 조회하고 후보 이미지의 JAR만 추출한다. 후보 컨테이너는 network none과 true 진입점으로 생성하며 실행하지 않고 제거한다. 운영 교체·마이그레이션은 하지 않는다.

deploy 모드는 EC2 파일 잠금과 Jenkins 동시 실행 금지로 중복을 막는다. 운영 DB 읽기 전용 덤프·체크섬·pg_restore 목록 검증을 거쳐 백엔드만 교체한다. 단일 compose.prod.yaml의 backend 이미지 한 줄만 원자적으로 갱신한다. 교체 전 사본·파일 권한·기존 설정 선택 파일을 보존하며, 다른 서비스와 시크릿 설정은 유지한다. 배포 후에도 같은 운영 Compose 파일을 사용한다.

배포 성공은 미적용 마이그레이션 0건·전체 체크섬 일치·실행 이미지 ID 일치·내부/외부 헬스 UP·DB/Redis/AI/Jenkins 컨테이너 ID 유지가 모두 충족된 경우다. 백업과 결과는 서버 제한 경로에, 비밀값 없는 버전/이미지/검사 결과만 Jenkins 산출물에 남긴다.

실패 또는 중단 시 DB 자동 복원이나 이전 이미지 자동 배포를 하지 않는다. DB 이력과 새 스키마 호환성을 먼저 확인한다. 이 검사만으로 업무 API 동작이나 백업의 전체 복원 가능성을 증명하지는 않는다. 중요한 스키마 변경은 기존 운영 백업 복사본의 격리 마이그레이션 시험도 수행한다.

## 별도 검증

`python -m unittest discover -s infra/ci -p "test_deploy_backend.py"`

회귀 검사는 실패 이력·체크섬 차이·운영 선행 버전·미적용 버전·순서 오류·비지원 이력과 읽기 전용 검사 경계를 확인한다. 실제 운영 교체 없이 check 모드도 실행해 이미지와 현재 운영 이력의 일치를 확인한다.
