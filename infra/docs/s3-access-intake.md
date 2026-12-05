# S3 사용 권한·저장 요구 인수 [S15P31C109-183]

- 확인일 2026-11-08. 코드 대조 기준 dev `6162682`.
- 근거는 [183번 Jira](https://ssafy.atlassian.net/browse/S15P31C109-183), 채원의 AWS 콘솔 조작 결과·공유 화면, [아키텍처 MD](../../docs/architecture/architecture_latest.md)다.

## 계정·리전·비용 조건

| 항목 | 확인 결과 |
| --- | --- |
| 자원 소유·제공자 | 채원의 개인 AWS 프로젝트 Hold My Coffee를 사용한다. 조직 관리는 Peachtalk Management Account에서 수행한다. 향후 클라이언트 인계 시 자원·권한·설정을 이전한다. |
| 계정 전환 | 채원이 유료 플랜 전환과 고급 기능 활성화를 완료했다. 기존 무료 프로젝트에서는 시드니 고정으로 서울 접근이 거부됐고, 전환 후 기존 프로젝트에서 서울 `ap-northeast-2`의 S3 버킷 생성 설정 화면 접근을 확인했다. |
| IAM·S3 접근 | IAM 역할 목록·역할 생성 버튼, S3 생성 설정 화면이 오류 없이 표시됐다. 콘솔 역할 표시는 AccountFullAccessRole이다. 실제 버킷 생성·IAM 정책 부여 및 서비스 인증 동작은 후속 구성·검증에서 확인한다. |
| 제공 EC2 인증 제약 | 11월 3일 Jira 기록상 제공 서버 역할의 S3 ListBuckets는 AccessDenied였다. 특정 버킷 접근까지 거부된다고 확대 해석하지 않는다. 개인 프로젝트 역할을 제공 EC2에 바로 연결할 수 있다고 가정하지 않는다. |
| 크레딧 | 관리 계정의 활성 크레딧 총 US$120, 사용·예상 사용액 US$0. AWS Free Tier US$100과 AWS Budgets 설정 활동 US$20이며 두 항목 만료일은 2027-11-03이다. 확인 시점 표시값이다. |
| 적용·공유 | 채원이 공유한 AWS Free Tier 적용 서비스 목록에 Amazon Simple Storage Service가 있다. 관리 계정의 계정별 크레딧 공유 기본 설정은 Hold My Coffee·관리 계정·Identity Delegated Admin 모두 활성화다. 실제 사용료 상계는 청구 후 확인하며 무료 사용을 보장하지 않는다. |
| 비용 관리 | 고급 기능 활성화 후 프로젝트 지출 한도 제거 조건을 확인했다. 기존 비용 예산의 수신·임계값과 Mattermost 비용 알림은 별도 후속 점검이다. 287번의 현재 범위는 EC2 CPU·메모리·디스크 알림이며 비용 알림 범위 추가는 별도 합의한다. |

## 저장 요구와 확보한 코드

- 회원 프로필·배경 이미지는 Spring 메인 API가 S3에 저장하고 앱이 반환된 URL을 표시한다. [S3ImageStorage](../../backend/api/src/main/java/com/peachfive/peachtalk/common/storage/S3ImageStorage.java)는 PutObject·DeleteObject와 base URL 기반 조회 주소 구성을 사용한다.
- 설정은 [backend/api/.env.example](../../backend/api/.env.example)의 `STORAGE_TYPE`, `STORAGE_BASE_URL`, `STORAGE_S3_BUCKET`, `STORAGE_S3_REGION`이다. [S3StorageConfig](../../backend/api/src/main/java/com/peachfive/peachtalk/common/storage/S3StorageConfig.java)는 SDK 기본 자격증명 체계를 사용한다. 실제 인증값은 저장소 밖에서 전달한다.
- TTS는 FastAPI의 음성 합성과 mp3 S3 저장·앱 재생이 후속 범위다. 현재 확보한 AI 자료에 실제 업로드 설정·객체 경로·접근 계약이 없으므로 김신정의 기능 자료가 준비될 때 인수한다.
- 채원이 회원 이미지·캐릭터 이미지 표시·TTS 음성 재생은 개발 중임을 확인했다. 기능이 준비된 후 실제 앱에서 검증한다. 캐릭터 프로필 URL 미등록 사례와 회원 이미지 업로드는 구분한다.

## 후속 정보와 완료 판단

| 후속 | 제공자·필요 정보·확인 시점 |
| --- | --- |
| 184번 경로·조회 방식 | 채원·BE 김은혜·AI 김신정. 버킷/객체 경로, 이미지 조회·음성 재생 공개 범위는 자원 구성 전에 합의한다. |
| 185번 자원·인증 구성 | 채원. 서울 버킷, 서비스별 최소 권한, 제공 EC2의 개인 계정 자원 접근 인증 방법을 구성 전에 검토한다. 버킷 생성·권한 부여 결과는 이 단계에서 기록한다. |
| 186번 저장소 시험 | 권한별 업로드·조회·삭제·거부와 테스트 객체 정리는 자원 구성 후 검증한다. |
| 175·176번 기능 연동 | BE·AI 기능 자료 인수 후 회원 이미지 및 TTS의 실제 서버·앱 경로를 각각 검증한다. |

183번의 계정·서울 접근·권한 제약·저장 요구·남은 정보를 기록했다. 문서 리뷰·dev 반영 후 이 인수 범위의 완료 처리가 가능하다.

AWS 크레딧·공유 조건은 [무료 티어 FAQ](https://aws.amazon.com/free/free-tier-faqs/)와 [공유 기본 설정](https://docs.aws.amazon.com/awsaccountbilling/latest/aboutv2/billing-pref.html), 전환 제약은 [고급 기능 안내](https://docs.aws.amazon.com/accounts/latest/reference/activate-advanced-features.html)를 참고한다.
