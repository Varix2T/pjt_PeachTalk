# 운영 배포 및 검증 인계 (S15P31C109-178)

과거 기록은 2026-11-13, dev `22767bc` 기준으로 보존한다. 현재 안내는 아래 2026-11-18 갱신 절을 따른다. 인수 범위와 완료 기준은 [Jira 178번](https://ssafy.atlassian.net/browse/S15P31C109-178)을 따른다.

## 과거 기록 — 파이프라인 재구축 전 인계

| 범위 | 확보한 기록 |
| --- | --- |
| 서비스와 관리자 웹 배포 | 11월 12일 `868c310417fd7ffbc323b6cca46cdd853d9eaca4`의 dev-ci #135가 성공한 뒤 ec2-ci #33이 자동 실행돼 성공했다. API·AI·Batch 실행 이미지의 ID와 커밋 라벨을 대조했고, AI 이미지로 기억 워커 10개를 확인했다. 내부·외부 API 헬스와 AI DB 헬스가 통과했고, 관리자 HTML의 HTTPS 응답과 서버 파일 해시가 일치했다. 이미지 ID와 릴리스 정보는 #33의 `.ci-state/production-release.json`에 보관됐다. [dev-ci #135](https://k15c109.p.ssafy.io/job/peachtalk-dev-ci/135/) · [ec2-ci #33](https://k15c109.p.ssafy.io/job/peachtalk-ec2-ci/33/) |
| 마이그레이션과 복원 | #31 실패 때 스키마 변경이 없는 것을 확인하고 이전 이미지로 복구했다. !268 수정 이후 기존 운영 권한으로 Alembic `0005 (head)`를 확인했다. PostgreSQL의 별도 격리 복원 증거와 Redis AOF 복원 계획은 [157번 백업·복구 절차](db-redis-backup-restore.md)에 있다. [MR !268](https://lab.ssafy.com/s15-final/S15P31C109/-/merge_requests/268) |
| CI 실패·중단 | 시험용 Push 웹훅의 실패·취소가 GitLab 상태와 해당 Jenkins 빌드 링크로 이어졌으며, 테스트 컨테이너·네트워크·볼륨 잔존이 모두 0이었다. [Jira 182번](https://ssafy.atlassian.net/browse/S15P31C109-182) |
| 실제 앱 연동 | APK v9에서 로그인·채팅·재로그인·푸시 수신·대화방 이동을 확인했다. APK v7에서 프로필·배경 이미지 저장 및 앱 표시를 확인했고, 삭제는 운영 API와 S3 객체 조회로 검증했다. Batch 단건 선제발화는 AI 생성·메시지 저장·FCM 발송과 기기에서의 알림 수신 기록을 구분해 참고한다. [APK v9 검증 및 Batch 인수 기록](https://ssafy.atlassian.net/browse/S15P31C109-174) · [회원 이미지 검증](https://ssafy.atlassian.net/browse/S15P31C109-175) |

확인된 배포 흐름은 `dev 병합 → GitLab 웹훅 → dev-ci 검사·이미지/관리자 웹 빌드 → ec2-ci 배포·검증`이었다. 사용자 요청은 `HTTPS → Nginx → 서비스`로 들어간다. 단일 EC2의 순차 교체는 API·AI 중단을 동반한다.

- **로그와 버전 조회**는 GitLab 커밋에서 Jenkins 실행을 찾아 dev-ci 원본 빌드 번호와 SHA를 확인한 뒤, ec2-ci 콘솔과 `production-release.json`의 이미지 ID·관리자 릴리스를 실제 서비스와 대조한다. 서비스별 점검 명령은 [실행·재배포 안내](service-runbook.md)를 참고한다.
- **재실행과 복구**는 실행 중인 배포와 Batch 잡을 먼저 확인하고 배포 잠금·현재 Compose 설정을 보존한다. 실패 위치와 마이그레이션 변경 여부에 따라 이전 이미지 복구 가능 여부를 판단한다. DB 복원 시험은 별도 대상으로 진행한다. [서버 자동 배포 절차](../ci/server-auto-deployment.md) · [백업·복구 절차](db-redis-backup-restore.md)
- **APK 요청**은 최종 성공 배포 기록과 실제 운영 SHA가 일치하는지 먼저 확인하고, 해당 커밋에서 PC로 수동 빌드·서명한다. 빌드 번호·SHA·파일 해시와 실기기 결과를 따로 남긴다. [APK 빌드 절차](../ci/server-auto-deployment.md#apk-요청을-받았을-때)

## 과거 기록 — 당시 후속 확인

| 항목 | 확인할 결과 |
| --- | --- |
| 재구축된 파이프라인 | 실제 GitLab 이벤트의 SHA와 Jenkins 체크아웃이 일치하고, 같은 이벤트가 중복 실행되지 않는지 확인한다. 성공한 원본 빌드의 산출물과 운영 이미지·관리자 릴리스가 일치하는지 대조한다. 실패·취소 상태 전파 및 테스트 자원 정리도 새 환경에서 확인한다. Jenkins 잡·로그 링크·재실행 경로는 실제 결과에 맞춰 갱신한다. [Jira 180번](https://ssafy.atlassian.net/browse/S15P31C109-180) |
| Batch 복구 | 복구 수정이 실행 이미지에 포함됐는지 대조한 뒤 중복 방지·종료·재시작 결과를 확인한다. #33의 정상 기동과 FCM 설정 유지 기록은 이 시험과 구분한다. [Jira 174번](https://ssafy.atlassian.net/browse/S15P31C109-174) |
| TTS와 BGM | TTS 합성 → S3 WAV 저장 → 인증 조회 → 호환 APK 재생 결과를 확인한다. BGM은 3곡의 S3 해시, 인증·비인증·Range 응답을 확인하고 APK 제작·실기기 재생 보류를 별도로 기록한다. [Jira 176번](https://ssafy.atlassian.net/browse/S15P31C109-176) · [Jira 383번](https://ssafy.atlassian.net/browse/S15P31C109-383) |
| 백업 운영 입력 | 정기 백업 주체·보관 위치·기간과 Redis 운영 백업 범위를 확인한다. Redis 격리 복원은 실행 후 결과를 연결한다. [157번 백업·복구 절차](db-redis-backup-restore.md) |

재구축 후 검증 결과를 추가할 때는 실행일·커밋·이미지·빌드 링크·기대 및 실제 결과·미검증 범위·다음 조치를 남긴다. 인증정보, 실제 환경값, 백업 원문은 인계 자료에서 제외한다.


## 현재 인계 — 2026-11-18

최신 대조 dev는 `021de541d00264565fc652d46c58d471ccc202fc`다. 채원이 운영 서버를 읽기 전용으로 조회했다. 위의 순차 교체·180번 대기 문구는 과거 시점 기록이며 현재 실행 지침으로 사용하지 않는다.

### 최종 성공 배포와 실제 실행

- [ec2-ci #94](https://k15c109.p.ssafy.io/job/peachtalk-ec2-ci/94/)의 Jenkins `build.xml`에서 최종 `SUCCESS`, 소요 335.131초를 확인했다.
- 해당 작업 공간 `.ci-state/production-release.json`은 `dev_build=185`, `ec2_build=94`, `result=DEPLOY_PASSED`, 위 소스 SHA를 기록한다. 원본 산출물은 [dev-ci #185](https://k15c109.p.ssafy.io/job/peachtalk-dev-ci/185/)다.
- 실제 API·AI·Batch 컨테이너가 모두 running이며 아래 이미지 ID가 릴리스 JSON과 일치했다. 기동·이미지 동일성 확인이며 전체 업무 기능 재검증은 아니다.

| 서비스 | 실제 이미지 ID |
| --- | --- |
| API | `sha256:7145be3984d7430efa3ad7e44b1cef4d0ec9791c92be91147366c0780c07a1ac` |
| AI | `sha256:35218cf2c4748e157702f3480216b3ad8e99309050824016a5b5c0a5d865d5fa` |
| Batch | `sha256:936ebb1c14e8393431ddfb411f32c0f265997d87add73ea06c03ff01d7be53a3` |

### 현재 배포·조회·재실행 경로

`로컬 개발 → MR 리뷰·dev 반영 → GitLab 웹훅 → dev-ci 검사·이미지/관리자 웹 빌드 → ec2-ci 대기열·원본 산출물 고정 → SSH 승인 검사 → API·AI 후보 선기동 → Nginx 전환 → 관리자 웹 교체`

사용자 요청 경로는 `HTTPS → Nginx → 현재 API 슬롯 → 해당 AI 슬롯`이다. 워커·Batch·maintenance는 관련 전환 절차에서 관리하고 DB·Redis·Jenkins 데이터와 기존 계정을 보존한다. [400번 전환 절차](rolling-deployment.md)와 [마이그레이션 복구 정책](migration-recovery.md)을 함께 따른다.

1. GitLab 커밋의 Jenkins 링크에서 원본 dev-ci SHA·빌드 번호를 확인한다. ec2-ci 콘솔, `production-release.json`, 실제 이미지 ID를 같은 소스로 대조한다. 운영 슬롯은 `active.json`과 `pair.json`·`worker.json`·`batch.json`·`maintenance.json`으로 확인한다.
2. 일반 재배포는 기존 ec2-ci 경로를 사용한다. 일반 수동 실행은 최신 성공 dev-ci 산출물을 선택하므로 과거 버전 고정 재배포로 해석하지 않는다. Replay나 구형 Compose 전체 재생성으로 우회하지 않는다.
3. 진행 중 배포·Batch 작업, 현재 DB 이력·이미지·승인을 먼저 확인한다. 마이그레이션이 있으면 [정책](migration-policy.md)의 호환·복구 검증 및 정확한 후보에 결합된 승인을 따른다.
4. 실패 시 콘솔·비공개 결과·`pending.json`을 보존하고 전환 경계와 DB 변경 여부로 복구를 판단한다. V23 이후 숨김을 무시하는 V22로 자동 복구하지 않는다. pending 파일만 지우거나 운영 DB를 자동 덮어쓰지 않는다. [백업·복원 절차](db-redis-backup-restore.md)를 참고한다.

180번 이벤트 필터와 400번 전환 검증은 완료 기록을 Jira에서 참조한다. 배포 흐름의 실제 검증 범위·실패 사례는 위 정책 문서에 보존하며, 모든 장애의 무중단 보장이나 Mattermost 실제 수신까지 완료한 것으로 확대하지 않는다.

### 검증 범위와 다음 조치

- 최신 서버는 #94 소스다. APK v18은 `5bfa87c` 기준의 별도 산출물이며 #94와 동일 소스라고 표시하지 않는다. 이전 #90 FAILURE와 v18 테스트·실기기 미검증 기록은 [검증 기록](../../exec/06-verification.md) 및 [당시 기준 JSON](../../exec/release-baseline.json)에 보존한다.
- Flyway V25·Alembic 0005는 앞선 11월 18일 조회 기록이다. 이번 조회에서 DB를 다시 검증하거나 변경하지 않았다.
- [174번](https://ssafy.atlassian.net/browse/S15P31C109-174)은 수정 버전의 Batch 실행 식별자·중복·종료/재시작 결과 기록, [176번](https://ssafy.atlassian.net/browse/S15P31C109-176)은 TTS 합성·S3 저장·인증 조회·앱 재생 연결 검증이 남아 있다.
- [383번](https://ssafy.atlassian.net/browse/S15P31C109-383)은 운영 BGM API 인증·Range·미등록 대상 검증이 남아 있다. APK 제작·실기기 재생 보류를 유지한다.
- Redis 격리 복원과 백업 운영 입력·신규 서버 재현·제출용 DB·외부 자산 인계는 기존 문서의 대기 범위를 유지한다. 담당자별 요청은 각 Jira의 기존 인수 기록을 재사용하며 새 요구나 완료 조건을 추가하지 않는다.
- 이번 문서 작업에서 재배포·유료 호출·기능 코드·시크릿·아키텍처 그림 변경은 하지 않았다. 178번은 MR 리뷰·dev 반영 확인 후 완료 여부를 판단한다.
