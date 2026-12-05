# 피치톡 프론트 API 연결 가이드

갱신: 2026-11-05. 경로·필드는 [API_CONTRACT.md](API_CONTRACT.md), 이름 변환은 [NAMING_CONVENTION.md](NAMING_CONVENTION.md)를 따른다. 구현 근거는 backend의 실제 컨트롤러·DTO와 사용자 제공 Notion CSV, S15P31C109-129 명세다.

## 설정·실행

frontend/.env.example을 참고해 .env에 EXPO_PUBLIC_API_BASE_URL을 지정한다. 서버 context path /api를 포함해야 한다. 기존 .env를 덮어쓰지 않는다.

- Android 에뮬레이터에서 같은 PC의 기본 backend: http://10.0.2.2:8080/api
- 실제 휴대폰: 접근 가능한 backend PC의 LAN IP 또는 배포 HTTPS 주소. 휴대폰의 localhost는 PC가 아니다.
- Expo/Metro 터널은 backend를 공개하지 않는다. 외부 네트워크에서 backend에 접근하려면 별도의 접근 가능한 주소가 필요하다.
- 로컬 BGM 시험은 `.env`에 `EXPO_PUBLIC_USE_LOCAL_BGM=true`를 지정한다. 개발 실행(`__DEV__`)에서 캐릭터 code에 대응하는 `assets/cinema/bgm/*.wav`를 재생한다. 등록된 개발용 파일이 없는 캐릭터는 서버 BGM을 사용한다. 설정이 false이거나 릴리스 빌드이면 서버 BGM을 사용한다.
- 환경변수 변경 후 Expo를 재시작한다. API 주소가 비어 있으면 API_NOT_CONFIGURED로 요청 전에 중단한다.
- EXPO_PUBLIC_*는 앱에 포함되므로 GMS·토스 시크릿 키와 DB 비밀번호를 넣지 않는다.
- 새 카드 결제에는 EXPO_PUBLIC_TOSS_CLIENT_KEY(토스 "API 개별 연동 키", test_ck_)가 필요하다. 결제위젯 키(test_gck_)로는 카드 등록창이 열리지 않으며, backend TOSS_SECRET_KEY와 같은 상점의 키여야 한다. 비어 있으면 저장 카드 결제만 할 수 있다.

푸시 알림(S15P31C109-280)은 Expo Go에서 동작하지 않는다(Android는 SDK 53부터 원격 푸시 미지원). Expo Go에서는 토큰 등록·알림 처리를 건너뛰고 나머지 기능은 그대로 쓴다. 알림까지 확인하려면 개발용 빌드를 설치한다.

- `google-services.json`(Firebase 앱 설정, APK에 그대로 들어가는 공개 값)은 frontend에 커밋돼 있고 app.json `android.googleServicesFile`로 연결된다.
- 개발용 빌드에는 JDK 17이 따로 필요하다. React Native의 Gradle 플러그인이 JDK 17로 컴파일하도록 고정돼 있기 때문이다(백엔드는 JDK 21 그대로). Gradle이 17을 자동으로 받으려다 GitHub 다운로드가 막히면, Microsoft OpenJDK 17을 받아 풀고 빌드 명령에 `-Porg.gradle.java.installations.paths=<JDK 17 폴더>`를 붙인다.
- 개발용 빌드: `ANDROID_HOME`을 Android SDK 경로로 지정한 뒤 `npx.cmd expo run:android`. app.json으로 `android/` 폴더를 만들고(.gitignore) APK를 설치한 뒤 Metro를 띄운다. `npm.cmd run android`는 Expo Go용이라 그대로 둔다.
- 알림 채널 이름은 `default`(app.json의 expo-notifications `defaultChannel`과 pushService의 채널 ID가 같아야 한다).

회원가입에는 실제 이용약관·개인정보처리방침 URL 및 버전도 지정한다. backend는 약관 종류·버전을 저장하지만 본문 URL이나 배포 주소를 제공하지 않는다. 미설정 상태에서는 가입을 완료한 것처럼 처리하지 않는다.

## 공통 클라이언트

apiConfig.ts는 주소·인증 헤더·메모리 세션을 관리한다. apiClient.ts는 fetch, 타임아웃, 취소, JSON/204, ApiError 및 1회 인증 갱신을 담당한다.
동시 만료 요청은 하나의 /auth/reissue를 공유한다. 로그인 계정이나 세션이 변경되면 이전 요청 결과로 새 세션을 덮어쓰지 않는다. 로그아웃 재요청에는 회전된 refreshToken을 사용한다. refreshToken은 기기 암호화 저장소에도 저장되어 앱을 다시 켜면 자동 로그인한다(웹 제외). 회전될 때마다 저장값도 바뀐다.
생성 요청·결제 요청의 5xx나 타임아웃에 자동 재전송하지 않는다. 실패 표시와 사용자의 명시적 재시도를 구분한다.

## 서비스와 화면

| 파일 | 연결 내용 |
| --- | --- |
| authService.ts | 로그인·가입·로그아웃·탈퇴. 로그인 요약 DTO는 /members/me 조회로 보완 |
| profileService.ts | 내 정보 조회·multipart 수정, 서버 필드→화면 모델 변환 |
| multipart.ts | application/json request 파트와 사진. native는 data URI, web은 Blob을 사용하고 비밀번호 JSON 임시 파일을 만들지 않음 |
| characterService.ts | 실제 목록·상세 조회. role은 선택, 서버 이미지 URL 사용 |
| chatApi.ts | 목록·방 열기·전송·이력·검색·주변 대화·읽음의 HTTP 계약 |
| chatService.ts | 화면 호환 함수·명시적 재전송. 가짜 답변 생성 없음 |
| subscriptionService.ts | 플랜·현재 구독·주문·구독 시작(저장 카드·새 카드)/해지·카드 조회/삭제, 결제 오류 분류(describeSubscribeError) |
| tossBilling.ts | 토스 카드 등록창 HTML 생성, 성공·실패 주소에서 authKey·오류 코드 추출, 카드사 앱 주소(intent://) 변환 |
| paymentPending.ts | 결과를 모르는 결제가 있었는지 앱 실행 중에 기억 (구독·결제 수단 선택 화면 공용) |
| TossBillingAuthModal.tsx | WebView 카드 등록창. 성공·실패 주소는 열지 않고 가로채서 결과로 넘김 |
| SubscriptionCheckoutScreen.tsx | 결제 수단 선택: 저장 카드 또는 새 카드로 결제, 처리 중 뒤로가기 차단 |
| healthService.ts | 공개 헬스 체크 |
| AppContext.tsx | 실제 로그인 결과 반영, 세션 종료 시 사용자별 화면 상태 제거. 로그인 뒤 푸시 토큰 등록, 로그아웃 직전 삭제 |
| pushService.ts | FCM 기기 토큰 등록·갱신·삭제, 알림 탭 → 열 채팅방 기억(이동은 AppNavigator), 앱 사용 중 알림 배너. expo-notifications는 개발용 빌드에서만 불러온다 |
| notificationSettingsService.ts | 알림 설정 조회·수정. 일시정지 전 두 설정을 계정별 기기 저장소에 보관하고 해제 시 복원한다. 일시정지 중 개별 토글은 비활성화한다. 야간 에티켓 시간은 서버 공통 규칙을 안내 |
| proactiveRetry.ts (utils) | 409 CHAT_PROACTIVE_IN_PROGRESS면 기다렸다 같은 메시지로 자동 재전송 |

가입은 생일과 두 필수 약관 동의를 받는다. 프로필에서 생일을 수정하지 않는다. 사진 삭제는 remove*Image 플래그로 요청하고, 기존 서버 URL을 기기 파일로 다시 업로드하지 않는다.
채팅방은 실제 방을 열고 최신 페이지를 조회한다. 목록은 GET /chats의 대화방·최근순·최근 메시지·읽지 않은 수를 사용한다. 전송·재시도 성공 응답의 사용자 메시지와 AI 답변을 함께 반영하므로, 뒤이은 이력 조회가 실패해도 사용자 메시지는 서버 ID를 갖는다. 읽음은 표시한 서버 메시지 ID로 요청한다. 시네마는 기존 로컬 이미지·수동 표정 선택을 유지하며 AI 감정 자동 연결은 보류한다.

## 검색 결과 이동과 양방향 이력

1. 검색어 입력 후 서버 검색을 호출한다. 최신순을 유지하고 nextCursor로 검색 결과를 더 가져온다.
2. 불러온 메시지면 스크롤만 한다. 불러오지 않은 메시지는 context 응답으로 창을 교체한 뒤 이동한다.
3. 위쪽 이력은 previousCursor→cursor, 아래쪽 이력은 nextCursor→after로 조회한다.
4. 각 방향의 응답 nextCursor를 그 방향의 다음 요청에 사용한다. null이면 해당 방향을 다 읽었다.
5. 목록에 중복 ID를 추가하지 않는다. 이전 검색어의 늦은 응답이 새 검색 결과를 바꾸지 못하게 한다.

화면에는 불러오기 상태·실패 안내·재시도와 이전/이후 대화 조회를 연결했다. 앱에서 BLOCKED 메시지를 만들어 표시하거나 미검사 AI 답변을 생성하지 않는다. 서버가 반환한 오류 코드를 구분한다.

## 유지·미연결 범위

- 색상·간격·타이포그래피와 시네마 이미지·표정·애니메이션은 유지한다. 서버 code로 로컬 시네마 자산을 선택하고 알 수 없는 캐릭터는 서버 대표 이미지로 대체한다.
- 공식 채널의 정적 브랜드 자료·공식 외부 링크는 유지한다. 개인 갤러리는 캐릭터 상세 API의 선택 필드 `galleryImages` 수신을 준비했으며, 현재 백엔드 구현 전까지 캐릭터별 로컬 사진 3장을 목업으로 사용한다. 제안 응답과 표시 우선순위는 `API_CONTRACT.md`를 따른다. API가 없는 개인 상세 소개·공지·FAQ·문의·채널 게시글·결제 내역·알림 화면은 기존 목업을 유지하고 API 연결 필수 주석을 남긴다. 실제 API가 있는 사용자·대화·플랜의 목업 대체는 제거했다.
- 채팅방 배경 사진은 사용자·캐릭터별 기기 저장소 설정이다. 서버 동기화 API가 있는 것으로 가장하지 않는다.
- 결제 이력·신고·공지/문의·야간·마케팅 알림 설정·기억 관리의 앱용 API는 아직 연결할 수 없다. (TTS 음성은 S15P31C109-328에서 연결했다. API_CONTRACT.md 채팅 절 참고) 기존 목업 화면은 준비 중 화면으로 바꾸지 않으며 실제 HTTP 동작과 구분한다. 계약이 없는 경로를 임의로 만들지 않는다.
- 실기기에서의 네트워크·multipart 업로드·토스 등록창·전체 UI 렌더링은 별도 확인이 필요하다. 타입 검사와 모의 테스트를 실제 서비스 검증으로 설명하지 않는다.

## 검증

frontend 폴더에서 실행한다.

```bash
npm.cmd run typecheck
npm.cmd test
```

apiServices.test.cjs는 모든 fetch를 모의 전송으로 대체한다. 인증·응답 변환·동시 갱신·타임아웃·검색 커서·전송 ID·프로필 multipart·구독 계약을 검사하며 실제 GMS·결제·서버를 호출하지 않는다. 기존 채팅 UI 테스트는 모의 hook 환경으로 동시 전송과 검색 결과 주변 대화·페이지 연결을 검사한다. 실제 기기 렌더링 검증은 아니다.
pushNotifications.test.cjs는 expo-notifications를 대역으로 바꿔 토큰 등록·삭제(Expo Go·권한 거절이면 생략), 알림 탭 → 열 채팅방, 알림 설정 API, 선제발화 409 자동 재전송을 검사한다. 실제 FCM 수신은 개발용 빌드에서 따로 확인한다.
tossBilling.test.cjs는 카드 등록창 HTML의 스크립트를 가짜 토스 SDK로 실행해 호출 인자·오류 보고를 확인하고, 성공·실패·카드사 앱 주소 판별을 검사한다. 실제 토스 등록창을 열지 않는다.
