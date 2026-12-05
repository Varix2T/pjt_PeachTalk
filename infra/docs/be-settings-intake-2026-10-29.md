# BE 설정 인수·미수령 대조 — 2026-10-29

- Jira: S15P31C109-150 / 최종 대조: S15P31C109-154 / Batch: S15P31C109-152.
- 작성: 채원 작업 근거를 Codex가 정리. 확인 기준은 원격 dev `1994a91cdd01f59dd9fee60aa76ce4b5b82558fa`, MR !70 소스 `62dcab301bb5e20d659a4f2ed52669af1980a435`다.
- 원격 조회·소스 대조·MR 본문/활동 확인만 수행했다. 서비스·빌드·서버 명령은 실행하지 않았고 실제 비밀값은 조회하지 않았다.
- 목표: 로컬 개발 → GitLab dev MR 반영 → 웹훅 → Jenkins 검증·빌드 → Docker 이미지 → EC2 컨테이너 교체. 사용자 요청: HTTPS → Nginx → 서비스 컨테이너.
- 현재: 사용자 확인으로 EC2 Jenkins 수동 CI #3의 테스트·AI/BE 이미지 빌드·동일 커밋 GitLab 결과 표시까지 확보했다. 웹훅 자동 실행·서비스 배포·공용 HTTPS는 미검증이다. 기존 WSL ssafy·홈·Jenkins 데이터 및 EC2 설정을 보존한다.

## 현재 서버 설정 기준 — 2026-11-05

- BE는 Maven 멀티모듈이며 API 설정 예시는 [api/.env.example](../../backend/api/.env.example), 실행 명령은 [BE README](../../backend/README.md)를 따른다. 루트 backend에서 Maven Wrapper를 실행한다. public Flyway V1~V10 파일은 저장소 확인 범위이며 운영 적용 결과와 구분한다.
- [서버 Compose 운영 안내](../deploy/README.md)의 prod 및 외부 backend.properties 주입 구성을 사용한다. DB·Redis 인증 입력과 실제 기동·접속 검증을 구분하며, 로컬 REDIS_HOST/PORT를 운영 인증 계약으로 대체하지 않는다.
- 서버 기동에는 JWT 키와 BILLING_KEY_SECRET이 필요하다. 실제 토스페이먼츠 빌링키 결제 선택 시 PAYMENT_GATEWAY=toss와 TOSS_SECRET_KEY가 필요하며, fake 동작은 실제 결제 검증이 아니다. 회원 이미지 S3 설정과 후속 TTS 음성 저장은 별개다.
- 아키텍처 v4에 BE–AI POST /chat 계약과 실연동 이력이 있다. 최신 이미지의 서버 경로 재검증 및 서버 간 인증은 172번에서 별도로 확인한다.
- MR !70은 d6dbe02로 dev에 반영됐다. 아래 Open 및 입력 대기 표는 10월 29일 조회 시점의 기록이다.

## 1. 설정별 근거·인수 상태·제공자·후속

아래 파일 경로는 위 dev 스냅샷 기준이다. 상태는 정보 인수와 실제 운영 적용을 구분한다. 제공자는 코드/기존 답변 담당자이며, 확인 전 새 담당 배정이나 답변 기한 확정을 뜻하지 않는다.

| 설정·입력 | 근거 파일·변경 커밋 | 확보 / 적용 대기 / 미수령 | 제공자·다음 확인 | 후속 티켓 |
| --- | --- | --- | --- | --- |
| 코드·빌드·실행 | backend/README.md, backend/pom.xml, backend/.mvn/wrapper/maven-wrapper.properties, backend/docs/local-db-setup.md; 기존 인수 MR !36 / 6d720759 | Java 21·Spring Boot 4.1.1·Maven Wrapper 3.9.15, Maven 실행/테스트, 내부 8080·/api 확보. GET /api/health는 생존 확인이며 DB/Redis 기능 판정과 구분 | BE 기존 자료·답변 확보, 재질문 불필요. 채원이 서버 실행 구성에 적용 | 168·171·178 |
| 서버 프로필·설정 주입 | backend/src/main/resources/application.properties, application-local.properties; c0e92e80·6ae26087 | 기본 local 및 local 파일의 DB/Redis 입력 확보. 전용 운영 프로필·외부 설정 주입 조합은 미확정. 단순히 prod로 이름만 바꾸면 local의 DB_HOST 매핑이 적용된다고 가정하지 않음 | 채원이 서버 구성안을 정리하고 BE 담당자와 합의. 다음 확인: 168번 Compose 구성 전 | 168·171 |
| JWT_PRIVATE_KEY / JWT_PUBLIC_KEY | application.properties, common/security/JwtKeyConfig.java, backend/.env.example; 4d72b6c7·bdd278ae | RS256, 개인키 PKCS#8·공개키 X.509, PEM/Base64 입력 확보. 키가 없을 때 local만 임시 키 생성. 운영 키 자체의 준비·주입·재기동 유지 검증은 적용 대기 | 김은혜 코드 근거 확보. 운영 키 준비·보관·주입은 채원. 다음 확인: 168·171번 적용 전 | 168·171·177 |
| DB_HOST / DB_PORT / DB_NAME / DB_USERNAME / DB_PASSWORD | application-local.properties; c0e92e80. application.properties 및 db/migration/V1~V5; 9b8207fa | 이름·JDBC 입력·내부 db:5432, public/Flyway·ddl-auto=validate·clean-disabled 및 별도 수동 초기화 불필요 답변 확보. 운영 계정/권한·실제 적용은 대기 | BE 기존 명세 확보. 권한은 155번에서 채원·BE 대조. 다음 확인: 169번 기동 전 | 168·169·171·177 |
| REDIS_HOST / REDIS_PORT 및 인증 | application-local.properties, backend/.env.example; c0e92e80·bdd278ae | host/port·내부 redis:6379 확보. 프로젝트 예시의 Redis 인증 입력·운영 연결 조합은 미수령/미확정. REDIS_PASSWORD가 구현됐다고 쓰거나 Spring 표준 외부 설정 가능성까지 불가능하다고 단정하지 않음 | 김은혜 등 BE 담당자·채원. 다음 확인: 156번 인증 구성 대조 후 169·171번 적용 전. 서버 인증만 단독 활성화하지 않음 | 156·168·169·171·177 |
| AI_CLIENT / AI_BASE_URL, 타임아웃·서버 간 인증 | application.properties, chat/service/FastApiAiClient.java; 30b568ca, MR !74. .env.example bdd278ae | fake/fastapi 선택, POST /chat, 연결 3초·응답 30초 확보. 별도 인증 헤더/공유 Secret 입력은 현재 클라이언트에서 확인되지 않음. 인증 방식 합의와 실제 BE–AI 연결은 대기 | 오양호(BE)·AI 담당자. 다음 확인: 172번 실제 연결 전. 기존 내부망 방향과 별도 인증 지원 여부를 구분 | 168·170·171·172 |
| AI_MEMBER_EVENT_CLIENT | application.properties, user/service/FakeAiMemberEventClient.java, backend/.env.example; 6ae26087·bdd278ae, MR !91 | 현재 fake만 구현. 회원 탈퇴 알림은 실제 FastAPI로 전송하지 않음. fastapi로 변경하면 구현체 부재로 기동 실패 가능. 실제 연동 계약·구현은 별도 대기 | 김은혜(BE)·AI 담당자. 85번 계약/담당자 구현 산출물 갱신 시 재대조, 인프라가 대신 구현하지 않음 | 168·171·172 (관련 계약 85) |
| STORAGE_TYPE / STORAGE_BASE_URL / STORAGE_S3_BUCKET / STORAGE_S3_REGION, AWS 인증 | application.properties, common/storage/S3StorageConfig.java, backend/.env.example; 8e952cd2, MR !85 | 회원 프로필·배경 이미지의 운영 저장소는 S3로 확정됐다(기존 합의, 2026-10-29 채원 재확인). fake는 개발·테스트용 기본값이며 운영 저장소 선택 대기가 아니다. STORAGE_TYPE=s3·버킷·리전·이미지 공개 주소 입력, SDK 기본 자격 증명 체계와 members/* PutObject·DeleteObject 요구 확보. 실제 S3 자원·권한·공개 주소 준비 및 업로드/삭제 검증만 적용 대기 | 김은혜 코드 명세 확보, 채원은 S3 권한·자원 사용 가능 여부부터 확인. IAM 역할은 코드 권장안이며 제공 EC2에 설정됐다고 주장하지 않음 | 183·184·185·186·168·175 |
| SES 설정·주입 계약 | backend/README.md·.env.example·application*.properties·pom.xml 및 소스 검색; 위 dev 기준 | SES 전용 설정명·클라이언트·서버 주입 계약을 확인하지 못함. 미구현 단정이 아니라 현재 조회 범위에서 미수령. 임의 변수명을 추가하지 않음 | 김은혜 등 BE 담당자에게 기존 질문 묶음으로 확인할 후보. 다음 확인: 187·188번 연동 입력 준비 전. 실제 메시지는 보내지 않음 | 187·188·189·168·171 |
| 별도 Batch 실행 입력 | backend/README.md·현재 dev 소스·열린 MR 목록, 152번 및 MR !36·!70 | 별도 실행 단위라는 합의는 확보. 코드/커밋·빌드/실행·프로필·설정·예약/수동 트리거·중복 방지·종료/재시작·정상 판정 자료는 기존 인수 대기 유지 | 오양호 기존 문의 건. 다음 확인: 152번 자료 갱신/173번 착수 전. 새 기한을 임의 확정하거나 중복 문의하지 않음 | 152·154·173·174·178 |

실제 비밀값은 저장소 밖의 접근 제한된 경로 또는 Jenkins 용도별 Credentials에서 필요한 단계에만 주입한다. 166번의 보관·주입 원칙을 재사용하며 .env·키·토큰·인증값을 Git/Jira/MR/이미지/로그에 넣지 않는다. 서비스 실행 입력은 168번에서 검증하며, 파일 경로만 만들었다고 실제 주입 완료로 기록하지 않는다.

176번 TTS·음성 S3는 AI 담당 입력과 별도 후속 범위다. BE 회원 이미지 S3 설정을 그대로 음성 업로드 계약으로 대입하지 않는다. 178번 인계에는 위 설정 근거와 적용/미수령 상태를 전달한다.

## 2. MR 대조 결과와 오래된 대기 구분

| MR | 직접 확인한 내용 | 판정 |
| --- | --- | --- |
| [!36](https://lab.ssafy.com/s15-final/S15P31C109/-/merge_requests/36) | Merged. BE DB/Redis/Flyway 답변·JWT 입력·V1~V5·Batch 대기를 정리. Overview 0 및 활동 내역 확인 | 본문/과거 문서의 병합 전 안내는 당시 기록. dev 미반영으로 재해석하지 않음 |
| [!70](https://lab.ssafy.com/s15-final/S15P31C109/-/merge_requests/70) | Open. 소스 62dcab30. 19개 문서의 분할 스토리 참조·기존 MR 병합 상태·오래된 입력 대기 정리. Overview 0 및 활동 내역 확인 | 문서 정리 진행됨. 미병합이며 최종 인수·서버 검증 완료와 다름 |
| [!74](https://lab.ssafy.com/s15-final/S15P31C109/-/merge_requests/74) | Merged. AI_CLIENT/AI_BASE_URL·타임아웃, 임시 응답 서버를 이용한 계약/오류 확인 | AI 클라이언트 입력 확보. 당시 실제 FastAPI 연동 검증은 아님 |
| [!85](https://lab.ssafy.com/s15-final/S15P31C109/-/merge_requests/85) | Merged. S3 설정·권한 명세, 로컬 테스트 172개 통과 기록 | 담당자 보고 근거. 실제 S3 업로드·삭제는 미검증 |
| [!91](https://lab.ssafy.com/s15-final/S15P31C109/-/merge_requests/91) | Merged. 탈퇴 알림 fake 설정·전체 212개 통과 기록·실제 연동 제한 | 담당자 보고 수치이며 새 Jenkins 실행 수치로 사용하지 않음 |
| 최신 dev | 1994a91, 채팅 이력/읽음 처리 !92 추가 | CI #3의 1573fac 이후 차이는 13개 채팅 Java 파일. 설정·인수 문서 차이는 없음. 새 SHA CI는 미실행 |

- public 최종 확인 필요, SQL 없음/No migrations found, Redis 호스트 포트 공개 전제는 과거 로컬 문구다. public/Flyway 답변과 V1~V5를 확보한 상태를 다시 미확정으로 돌리지 않는다.
- MR !70의 DB/Redis·FE 기존 MR 병합 상태 정리는 재사용한다. 그 병합이 실제 서버 적용 성공이나 모든 미수령 해소를 의미하지 않는다.
- 열린 MR은 !70과 주간 KPT !67 두 건이었다. 조회 시점에 새 Batch/SES 자료 MR은 확인되지 않았으며 담당자 로컬 작업까지 없다고 단정하지 않는다.
- 기존 인수 문서의 758641d는 당시 대조 스냅샷이다. 오늘 확인한 AI·S3·탈퇴 설정과 EC2 CI 결과를 과거 문서 전체가 이미 포함한다고 해석하지 않는다.

## 3. 완료 조건과 현재 남은 일

### 150번

현재 완료 기준은 설정별 근거 파일/커밋, 확보/미수령, 제공자와 후속 스토리 적용 항목을 기록하는 것이다. 위 표로 이를 정리했으며 실제 비밀값 수령·전체 운영 배포를 새 완료 조건으로 추가하지 않는다. 인증·SES·서버 프로필의 남은 확인은 미수령/미확정으로 남긴다.

이번 기록은 MR !70에서 검토할 수 있게 연결한다. 150번의 기존 MR !36 병합과 오늘의 추가 기록 반영을 구분하고, 팀 리뷰·dev 반영 및 Jira 전체 완료 기준 확인 후 채원 확인을 받아 상태를 바꾼다. 현재 상태는 변경하지 않는다.

### 154번

인수 완료/적용 대기/미수령과 후속 연결은 위 표로 갱신했다. 남은 항목은 다음과 같다.

1. 최신 대조 기록과 기존 !70 변경에 대한 팀 리뷰 및 dev 병합 확인.
2. Jira 본문의 직접 선행 150·152번 결과 확인. 152번 Batch 미수령을 전체 확보로 표시하지 않는다.
3. 미수령이 있다는 사실과 목록 정리 완료를 구분한다. 선행 처리·완료 판단에 대한 채원 확인 없이 상태를 변경하지 않는다.

자료의 미수령 때문에 준비된 메인 API/AI 구성·검증까지 일괄 중단하지 않는다. 서버 운영 검증은 168~178번, S3/SES는 해당 후속 티켓으로 유지한다.

## 4. 이번 작업의 검증 범위

원격 dev 및 !70 소스를 fetch하여 checkout/merge 없이 대조하고, 별도 작업 공간에서 이 문서를 작성했다. 본체 dev 작업 파일·로컬 계정·서버 설정은 수정하지 않는다. 상대 링크·참조 경로·공백·스테이징 범위를 확인하고 결과를 MR에 기록한다. 앱 테스트·CI·서버 빌드·실제 외부 API 호출은 수행하지 않는다. Jira 상태 변경과 MR 병합은 채원 확인 전 수행하지 않는다.
