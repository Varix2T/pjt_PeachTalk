# 환경변수·계정·설정 파일

기준 소스는 README의 고정 SHA다. 아래 경로는 저장소 루트 기준이다. `.env.example`은 개발 기본값을 포함하므로 그대로 운영 설정으로 쓰지 않는다. 실제 비밀값은 이 문서나 Git에 넣지 않는다.

## 설정 원본과 주입 위치

| 대상 | 저장소에서 확인할 파일 | 실행 설정 |
| --- | --- | --- |
| API | backend/api/.env.example, backend/api/src/main/resources/application.properties | `SPRING_PROFILES_ACTIVE=prod`, `SPRING_CONFIG_IMPORT=file:/run/secrets/backend.properties` |
| Batch | backend/batch/.env.example, backend/batch/src/main/resources/application.properties, infra/compose.batch.yaml | `prod`, `/run/secrets/batch/batch.properties` |
| AI·워커 | ai-service/.env.example, ai-service/persona.env.example, ai-service/persona-sonnet.env.example | `APP_ENV=prod`, `/app/.env` 읽기 전용 마운트 |
| 앱 | frontend/.env.example, frontend/app.json, frontend/google-services.json | 빌드할 때 공개 설정 주입 |
| 관리자 웹 | admin-web/.env.example, admin-web/vite.config.ts | API_PROXY_TARGET은 로컬 개발용. 배포 파일에는 비밀값 없음 |
| DB·Redis | infra/compose.prod.yaml, infra/deploy/compose.bootstrap.yaml | DB 암호 파일·초기화 SQL·redis.conf는 서버 밖에서 준비 |
| CI | Jenkinsfile, Jenkinsfile.admin-deploy | Credentials ID로 GitLab·SSH·known_hosts 참조. 실제 설치 버전 대조 필요 |

운영 설정 파일명은 배포마다 달라질 수 있다. 실행 컨테이너의 마운트 원본과 컨테이너 내 설정 경로를 대조해 인계한다. 비밀 파일 내용은 출력하지 않는다.

## 메인 API

| 설정 | 용도·운영 준비 | 필수 조건 / 비밀 |
| --- | --- | --- |
| spring.datasource.url / username / password | `jdbc:postgresql://db:5432/peachtalk` 형식, BE 계정 | prod 필수 / 암호 비밀 |
| spring.data.redis.host / port / password | 같은 Redis 서버, 기본 내부 포트 6379 | 인증 사용 시 암호 필수·비밀 |
| JWT_PRIVATE_KEY / JWT_PUBLIC_KEY | RS256 고정 키. private=PKCS#8, public=X.509, Base64 한 줄 또는 지원 PEM | prod 필수 / 개인키 비밀 |
| BILLING_KEY_SECRET | 32바이트 Base64 AES-256-GCM 키 | 필수·비밀. 기존 빌링키 복호화에 기존 키 필요 |
| AI_CLIENT / AI_BASE_URL | `fastapi`, 배포된 AI 내부 주소 | 실제 채팅 필수. 슬롯별 주소는 실행 구성 사용 |
| AI_GUARDRAIL_CLIENT / AI_TTS_CLIENT | 실제 기능은 `fastapi` | `fake`로 기능 성공을 판정하지 않음 |
| AI_MEMBER_EVENT_CLIENT | 기준 예시 기본 `fake` | 가입·채팅 설정과 별개. 지원 범위 확인 없이 변경하지 않음 |
| STORAGE_TYPE / STORAGE_BASE_URL | `s3`, `https://<호스트>/api/images` | 실제 이미지 기능 필수 |
| STORAGE_S3_BUCKET / STORAGE_S3_REGION | 비공개 버킷 / `ap-northeast-2` | S3 사용 시 필수 |
| PAYMENT_GATEWAY / TOSS_SECRET_KEY | `toss`, 동일 상점의 API 개별 연동 키 | toss 선택 시 필수 / 시크릿 비밀 |
| MAIL_CLIENT / MAIL_USERNAME / MAIL_PASSWORD / MAIL_FROM | `smtp`, 발송 계정·앱 비밀번호·발신 주소 | smtp 선택 시 필수 / 비밀번호 비밀 |
| MAIL_HOST / MAIL_PORT | 기본 `smtp.gmail.com` / `587`, STARTTLS | 공급자 변경 시 함께 변경 |
| RENEWAL_ENABLED | 정기결제, 기본 true | 복원·격리 검증에서는 false |
| FIRST_PAYMENT_RECOVERY_ENABLED | 첫 결제 복구, 기본 true | 복원·격리 검증에서는 false |
| REFUND_RECOVERY_ENABLED | 환불 복구, 기본 true | 복원·격리 검증에서는 false |

로컬 `DB_HOST/PORT/NAME/USERNAME/PASSWORD`, `REDIS_HOST/PORT`는 개발 프로필 예시다. prod에서는 위 Spring datasource·Redis 프로퍼티를 외부 파일에 명시한다. 예시 `.env`를 생성하는 것만으로 prod 설정이 모두 주입된다고 가정하지 않는다.

## AI와 기억 워커

| 설정 | 설명 |
| --- | --- |
| APP_ENV / APP_TIMEZONE | `prod` / `Asia/Seoul` |
| DATABASE_URL | `postgresql+psycopg://<AI계정>:<암호>@db:5432/peachtalk`. 암호 포함, URL 특수문자 인코딩 필요 |
| GMS_API_KEY | GMS 호출 인증, 비밀 |
| GMS_MODEL / GMS_CHAT_URL / GMS_PROTOCOL | 답변 생성 모델·전체 주소·프로토콜을 한 묶음으로 지정. OpenAI/Anthropic 형식을 혼용하지 않음 |
| GMS_TIMEOUT_SECONDS / CHAT_TIMEOUT_SECONDS | 예시 각 25초. API 읽기 시간·잠금 TTL과 맞춰 사용 |
| GUARDRAIL_MODEL / GUARDRAIL_CHAT_COMPLETIONS_URL / GUARDRAIL_TIMEOUT_SEC | 별도 입력·출력 검사 모델·주소·시간 |
| EMBEDDING_MODEL / EMBEDDING_URL | 기본 text-embedding-3-small. 모델 변경은 저장 벡터 호환성 검증 필요 |
| MEMORY_GATE_* / MEMORY_EXTRACT_* | 게이트·추출 모델·주소·프로토콜. 미설정 시 동작은 기준 예시 파일 참고 |
| MEMORY_WORKER_ENABLED | 별도 워커 운영 시 false. API 안 워커와 중복 실행하지 않음 |
| MEMORY_WORKER_INTERVAL_SECONDS 등 | 폴링·lease·재시도·완료 작업 보존 설정은 ai-service/.env.example의 선택값 참고 |
| TTS_GMS_URL / TTS_GMS_MODEL / TTS_GMS_VOICE | GMS 음성 생성 설정 |
| TTS_RUNPOD_URL / TTS_RUNPOD_TOKEN | 음색 변환 `/convert` 주소·공유 토큰. 토큰 비밀 |
| TTS_NIAH_SYNTHESIS_URL | 해당 voice_id가 사용하는 전용 `/synthesize` 주소. 특정 ID를 새 IP 기본값으로 고정하지 않음 |
| TTS_GMS_VOICE_STYLES | 선택 덮어쓰기. DB voice_id와 합성 구현의 연결 확인 |
| STORAGE_S3_BUCKET / STORAGE_S3_REGION | API와 같은 비공개 버킷. chat-audio 키 저장 |
| AWS 인증 | SDK 기본 인증 체인 또는 전용 credentials 파일. 실제 키는 Git 제외 |

2026-11-17 운영 기록에서는 아야·코미의 오래된 `TTS_GMS_VOICE_STYLES` 덮어쓰기를 제거해 기준 코드의 기본 지시문을 사용했다. 기준 커밋의 예시 파일에 남아 있는 `ayaa_voice` 덮어쓰기를 그대로 복사하면 아야의 운영 변경을 되돌릴 수 있다. 해당 예시 파일에는 `komi_voice` 항목이 없다. 새 캐릭터 음성은 DB voice_id와 외부 음성 리소스를 등록해 연결한다.

## Batch와 예약 작업

| 설정 | 운영 의미 |
| --- | --- |
| SPRING_PROFILES_ACTIVE / SPRING_CONFIG_IMPORT | prod / 전용 batch.properties |
| SPRING_MAIN_KEEPALIVE | 모든 스케줄을 꺼도 상주가 필요한 Compose 구성에서는 true |
| datasource / Redis | API와 같은 DB·Redis, public 쓰기 및 batch 메타 관리 권한 |
| AI_CLIENT / AI_BASE_URL | fastapi / 실제 AI 주소 |
| SCHEDULE_CLIENT | 생략하면 AI_CLIENT를 따름 |
| PUSH_CLIENT / FCM_SERVICE_ACCOUNT_FILE | fcm / 컨테이너 내 서비스 계정 JSON 경로 |
| peachtalk.proactive.scan-cron | 기본 `0 0 * * * *` (매시간 정각) |
| peachtalk.proactive.send-cron | 기본 `0 * * * * *` (매분) |
| peachtalk.event.send-cron | 기본 `0 * * * * *` (이벤트 매분 발송) |
| peachtalk.proactive.zone | Asia/Seoul |

격리 복원 검증에서는 **세 cron 모두 `-`**로 비활성화한다. `spring.batch.job.enabled=false`만으로 `@Scheduled`가 꺼지지 않는다. Compose 환경변수가 파일보다 우선할 수 있으므로 주입 경로 전체를 확인한다. Batch는 같은 대상 DB에 하나만 운영한다.

## 앱 공개 설정

| 변수 | 값·조건 |
| --- | --- |
| EXPO_PUBLIC_API_BASE_URL | 기준 `https://k15c109.p.ssafy.io/api`, 끝 슬래시 없음 |
| EXPO_PUBLIC_TERMS_URL / TERMS_VERSION | 실제 게시 약관 URL·버전. 비어 있으면 가입 진행 제한 |
| EXPO_PUBLIC_PRIVACY_URL / PRIVACY_VERSION | 실제 개인정보처리방침 URL·버전 |
| EXPO_PUBLIC_TOSS_CLIENT_KEY | 서버 시크릿과 같은 상점·환경의 클라이언트 키. 결제위젯 키와 구분 |
| EXPO_PUBLIC_USE_LOCAL_BGM | 릴리스 false, 서버 BGM 사용 |

`EXPO_PUBLIC_*`는 APK에 포함된다. DB·GMS·토스 시크릿·AWS 비밀키를 넣지 않는다. APK v18 빌드 시 사용한 약관 URL·버전 등 공개 설정 전체는 별도 인계 입력이다.

## 계정과 소유권

- DB `peachtalk`, 관리자 `peachtalk_admin`. BE는 public, AI는 ai, Batch는 public 업무 데이터와 batch 실행 기록을 사용한다. 실제 서비스 역할명·권한은 인계 시 비밀값 없는 조회로 확정한다.
- 관리자 웹은 회원 로그인과 관리자 권한을 사용한다. Google 발송 계정·Linux 계정·Jenkins 계정과 구분한다. 최초 관리자 지정은 기준 DB 구조와 담당자 절차로 처리하며 임의 기본 관리자 암호를 배포하지 않는다.
- Redis는 토큰·잠금 저장소다. 다른 환경으로 로그인 토큰을 그대로 이관하지 않고 재로그인하도록 준비한다.
- PEM, keystore, SMTP 앱 비밀번호, Firebase 서비스 계정 JSON, 실제 .env는 저장소 밖 접근 제한 위치에서 전달한다.
