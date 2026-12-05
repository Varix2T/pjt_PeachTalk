# 외부 서비스 준비

아래는 기준 소스와 팀 인수 자료에 따른 프로젝트 연동 절차다. 콘솔 UI와 계약·사용 한도는 실제 인계 시 해당 계정에서 확인한다.

| 서비스 | 가입·준비 절차 | 연결 설정 | 정상 판정 |
| --- | --- | --- | --- |
| AWS EC2 | AWS 계정에서 대상 리전·서버·접속 권한 준비, Ubuntu·디스크·보안 그룹·DNS·TLS 구성 | Docker·Nginx, 필요한 HTTPS와 관리 접근 경로 | 외부 HTTPS API 헬스, 내부 DB·AI 연결 |
| AWS S3 | 비공개 버킷 생성, API·AI 자격증명별 대상 prefix 권한 부여 | STORAGE_S3_BUCKET/REGION, credentials 또는 IAM 역할 | API를 통한 이미지 업로드·조회, AI WAV 저장·API 조회 |
| SSAFY GMS | 팀에 배정된 계정·키와 사용 가능한 모델·한도 확인 | GMS_API_KEY, 모델·URL·프로토콜, 임베딩·가드레일 설정 | 응답 생성·안전성 검사·기억 추출·검색 각각 확인 |
| GMS 음성 생성 | GMS 계정에서 프로젝트가 사용하는 음성 모델 접근 준비 | TTS_GMS_URL/MODEL/VOICE | 새 WAV 합성 성공 |
| RunPod | 계정·GPU 실행 환경·워커 코드·모델 파일·접근 토큰 준비 | TTS_RUNPOD_URL/TOKEN, 필요한 TTS_NIAH_SYNTHESIS_URL | /convert 및 해당 /synthesize 경로 응답 |
| 토스페이먼츠 | 개발자센터 상점과 자동결제 연동 권한 준비, 같은 상점의 API 개별 연동 키 발급 | 서버 TOSS_SECRET_KEY, 앱 EXPO_PUBLIC_TOSS_CLIENT_KEY | 테스트 카드 등록·구독·결제 결과 조회 |
| Firebase/FCM | Firebase 프로젝트에 Android 앱 com.peachtalk.app 등록, Android 공개 설정 및 서버 서비스 계정 발급 | frontend/google-services.json, Batch FCM_SERVICE_ACCOUNT_FILE | 앱 토큰 등록 → Batch 발송 → 단말 수신·탭 이동 |
| Gmail SMTP | 발송용 Google 계정과 사용 가능한 2단계 인증·앱 비밀번호 준비 | smtp.gmail.com:587, STARTTLS, MAIL_* | 비밀번호 재설정 메일 수신·코드 처리 |
| GitLab·Jenkins | 저장소 읽기 권한, Jenkins 잡·웹훅·Credentials·배포 게이트 준비 | GitLab read / SSH / known_hosts Credentials 참조 | 원본 SHA와 빌드·배포 산출물 SHA 일치 |

## 서비스별 프로젝트 특이사항

### S3

`members/`, `characters/`, `photocards/`, `chat-audio/`의 필요한 읽기·쓰기·삭제 권한을 호출 주체별로 준비한다. API는 회원·캐릭터·포토카드 이미지와 음성 조회를 중계하고, AI는 합성 음성을 저장한다. 앱이 비공개 버킷에 직접 접근하는 구성이 아니다. BGM 등 추가 자산의 키·조회 방식도 제출 데이터에서 확인한다.

DB에는 객체 키만 있으므로 덤프를 복원해도 실제 이미지·음성·BGM 파일이 복원되지 않는다. 제출용 버킷 또는 자산 목록과 별도 전달 경로가 필요하다. 만료된 외부 URL만 남기지 않는다.

### GMS·RunPod

GMS 키를 사용할 수 없는 환경에서는 별도 공급자 계약과 URL·모델·프로토콜 호환성 확인이 필요하다. 키 이름만 바꾸면 다른 서비스로 자동 이식되는 것으로 설명하지 않는다.

RunPod 워커는 이 저장소의 서버 Compose에 포함된 서비스가 아니다. GPU 이미지·코드 버전·모델 파일·음성 리소스·기동 명령·엔드포인트·인증 방식 인계가 추가로 필요하다. 저장소의 `ai-service/docs/tts-niah-pipeline.md` 및 TTS 구현을 함께 참고한다. URL과 토큰만으로 외부 워커를 새로 설치할 수 있다고 보장하지 않는다.

LLM·TTS 실행, GPU 가동, 저장·전송에는 사용량 또는 비용이 발생할 수 있다. 재현 시험 전에 대상 계정의 한도·결제 환경을 확인한다.

### 토스·FCM·SMTP

- 테스트 상점과 실제 상점을 구분한다. 실제 결제·환불을 시연용 데이터 초기화 수단으로 사용하지 않는다.
- Firebase Android 설정은 앱용 공개 설정이고 서버 서비스 계정 JSON은 비밀값이다. 같은 프로젝트인지 확인한다.
- 푸시 발송 성공과 단말 수신 성공은 다르다. OS 알림 권한·앱 배터리 제한·토큰 최신성을 확인한다.
- SMTP 앱 비밀번호는 Google 로그인 비밀번호·서비스 관리자 비밀번호와 별개다. 발신 주소와 인증 계정의 관계를 확인한다.

## 아직 확보해야 할 외부 인계 자료

RunPod 재구축 자료와 모델 전달 권한, 신규 계정의 GMS 사용 가능 범위, 실제 이용 중인 계정별 권한·담당자, 제출용 S3 자산 전달 범위를 확정한다. 키 원문을 이 목록에 기입하지 않는다. 기존 연결이 동작한다는 사실과 신규 소유자의 계정으로 재구축 가능하다는 사실은 구분한다.
