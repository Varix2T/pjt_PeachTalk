## 설치·실행

Node.js 22.13 이상이 필요합니다. 아래 명령어는 `frontend` 폴더에서 실행하세요.

```bash
npm.cmd ci
```

PC와 휴대폰이 같은 Wi-Fi일 때:

```bash
npm.cmd run start
```

다른 Wi-Fi일 때 Expo 터널로 접속을 시도하려면:

```bash
npx.cmd expo start --tunnel
```

`Cannot read properties of undefined (reading 'body')` 오류가 나오면, Git Bash에서 로컬 터널 설정을 백업하고 다시 실행하세요.

```bash
mv .expo/settings.json .expo/settings.json.bak
npx.cmd expo start --tunnel
```

`.expo/settings.json`이 없으면 `mv` 명령은 건너뛰세요. 같은 오류가 계속되면 Expo의 ngrok 터널 연결 자체가 실패한 것이므로 `npm.cmd ci`를 반복해도 해결되지 않습니다.

휴대폰의 Expo Go로 터미널에 표시된 QR 코드를 스캔하세요. Android 에뮬레이터를 사용할 때는 `npm.cmd run android`를 실행합니다.

## 사용 기술

| 영역 | 기술 |
| --- | --- |
| 모바일 앱 | Expo SDK 57, React Native 0.86, React 19, TypeScript |
| 화면 이동 | React Navigation 7 (Stack, Bottom Tabs) |
| 상태·데이터 | React Context, Spring Boot API 서비스 및 API 미구현 화면의 기존 목업 |
| UI | lucide-react-native, react-native-svg, react-native-safe-area-context |
| 개발·접속 | Node.js, npm, Metro, Expo Go, @expo/ngrok |

인증·프로필·캐릭터·채팅·구독·카드에는 실제 API 호출을 연결했습니다. 개인 갤러리는 캐릭터 상세 API의 선택 필드 `galleryImages`를 받을 수 있도록 준비했으며, 현재 백엔드 지원 전까지 캐릭터별 대표·무대·카페 사진 목업을 사용합니다. 제안 형식은 `api/API_CONTRACT.md`에 기록했습니다. API가 없는 개인 상세 소개·공지·FAQ·문의·게시글·결제 내역·알림 화면은 기존 목업을 유지하며 코드에 `이 페이지는 API 연결 필수` 주석을 남깁니다. 디자인 상수와 로컬 시네마 자산은 유지합니다. 실제 서버·GMS·결제 호출 검증 결과를 뜻하지 않습니다.

실행 전에 `frontend/.env.example`을 참고해 `.env`에 `EXPO_PUBLIC_API_BASE_URL`을 지정하세요. `/api`를 포함한 실제 주소가 필요합니다. 회원가입의 약관 URL·버전도 실제 게시된 값으로 지정합니다. 새 카드로 구독 결제를 하려면 `EXPO_PUBLIC_TOSS_CLIENT_KEY`(토스 API 개별 연동 키 `test_ck_...`)도 지정합니다. 로그인하면 Refresh Token을 기기 암호화 저장소에 저장해, 앱을 다시 켜도 자동으로 로그인됩니다(최대 14일, 웹 제외).

회원 프로필·배경 사진은 비공개 저장소에 있어 서버 이미지 조회 API(`GET /api/images/{키}`)로 받습니다. 앱은 `EXPO_PUBLIC_API_BASE_URL` + `/images/`로 시작하는 주소에만 로그인 토큰을 붙이므로(`src/state/useAuthImageSource.ts`), 백엔드 `STORAGE_BASE_URL`을 같은 주소 + `/images`로 맞춰야 사진이 보입니다. 예를 들어 에뮬레이터에서 `http://10.0.2.2:8080/api`를 쓰면 백엔드는 `http://10.0.2.2:8080/api/images`입니다. 다르면 토큰 없이 요청해 기본 이미지로 표시됩니다. 토큰을 붙이는 서버 이미지는 `react-native`의 `Image`가 아니라 `expo-image`로 그립니다. Expo Go Android의 `react-native` `Image`는 source에 headers를 넣어도 실제 요청에 싣지 않아 401이 납니다(S15P31C109-319에서 로컬 접속 기록으로 확인). 새 화면에서 회원 이미지를 보여 줄 때는 공통 `Avatar`를 쓰거나 `useAuthImageSource` + `expo-image`를 함께 씁니다.

타입 검사와 모의 회귀 검증은 `npm.cmd run typecheck`, `npm.cmd test`로 실행합니다.

## API 연동 문서

| 문서 | 내용 |
| --- | --- |
| [API_CONTRACT.md](api/API_CONTRACT.md) | 실제 backend 경로·DTO, 채팅 검색·주변 대화·양방향 이력 계약 |
| [NAMING_CONVENTION.md](api/NAMING_CONVENTION.md) | React Native 코드·API 필드 네이밍과 변환 책임 |
| [API_INTEGRATION_GUIDE.md](api/API_INTEGRATION_GUIDE.md) | 환경 설정, 서비스 연결 지점, 유지할 목업과 검증 범위 |

## 목업 스타일 확인 (S15P31C109-35)

`docs/mockup 수정/`의 참고 이미지를 기준으로 크림 핑크 배경, 네이비 본문, 핑크 버튼·배지를 적용했습니다. 공통 색상은 `src/theme/colors.ts`에서 관리합니다.

배경·버튼·글자 색상 코드, 간격과 화면별 예외는 [목업 기본 스타일 규칙](MOCKUP_STYLE_GUIDE.md)을 참고하세요.

- 하단 메뉴: 캐릭터·채팅·더보기 3개 탭
- 포토카드 사진첩(S15P31C109-382): **더보기 → 포토카드 사진첩**에서 얻은 카드를 캐릭터별로 3장씩 한 줄에 보여 주고, 카드를 누르면 크게 본다. 화면에 들어올 때마다 `GET /api/photocards/me`로 다시 불러온다. 채팅 중 답변과 함께 카드를 얻으면(메시지 전송 응답의 `acquiredPhotocard`) "포토카드를 얻었어요!" 창을 띄우고, **사진첩 보기**로 바로 이동할 수 있다. 카드 사진은 비공개라 로그인 토큰을 붙여 받는다(`PhotocardImage`). 등급 테두리 색은 `photocardGradeColor`가 정한다
- 그룹 화면: 각 캐릭터 프로필의 **채널 바로가기**에서 피치걸스 공식 채널로 진입하며 하단 메뉴를 유지
- 캐릭터 상세: 미니 캐릭터·말풍선은 해당 캐릭터의 개별 채널로, 하단 **채널 바로가기**는 피치걸스 공식 채널로, **1:1 대화하기**는 해당 캐릭터 채팅으로 연결
- 채팅: 밝은 말풍선·핑크 사용자 말풍선, 음성 버튼, 남은 메시지 안내
- 채팅방 더보기는 오른쪽 상단 팝업으로 표시하며, **시네마 버전으로 전환 / 채팅 버전으로 전환**으로 같은 대화를 두 방식으로 볼 수 있음
- 더보기 왼쪽의 돋보기로 현재 대화방 메시지를 검색. 검색 결과를 누르면 채팅 버전의 해당 메시지로 이동하고 강조 표시하며, 시네마 버전에서도 같은 검색을 사용
- 시네마 버전: 큰 캐릭터 이미지, 하단 대사 카드·음성 버튼·이전/다음 대사, 공통 메시지 입력창 제공. 상단 **이전 대화**를 누르면 채팅 버전으로 돌아감
- 채팅방 설정에서 선택한 배경색·사진과 사용자 프로필 사진은 그대로 사용

변경 후 `npm.cmd run typecheck`로 타입을 검사하세요. Expo Go에서는 캐릭터 목록 → 프로필 → 피치걸스 공식 채널 → 멤버 목록 왕복, 프로필 → 1:1 대화 → 메시지 전송 → 뒤로가기, 3개 탭 전환을 확인합니다. 작은 화면과 키보드가 열린 상태에서 입력창·버튼·긴 문장이 잘리지 않는지도 확인하세요.
