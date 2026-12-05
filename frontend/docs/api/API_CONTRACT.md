# 피치톡 앱 API 계약

기준: 2026-11-03, 저장소의 Spring Boot 컨트롤러·DTO, 사용자 제공 Notion API 목록 CSV, S15P31C109-129 채팅 검색·주변 대화 명세.
CSV는 경로·메서드 목록이며 본문 DTO를 포함하지 않는다. CSV의 인증 여부 및 AUTH-6 경로가 코드와 다른 부분은 현재 컨트롤러·SecurityConfig를 따른다. 실행 서버에서의 동작 검증이나 Jira 완료 상태를 뜻하지 않는다.

## 공통

- 앱은 Spring Boot만 호출한다. Base URL은 `EXPO_PUBLIC_API_BASE_URL`이며 `/api`를 포함한다.
- 아래 경로는 `/api`를 제외한 상대 경로다. `/api/api`로 중복 연결하지 않는다.
- 공개 요청: `GET /health`, `POST /auth/signup`, `/auth/login`, `/auth/reissue`. 나머지 경로는 현재 SecurityConfig상 Bearer 인증이 필요하다.
- 일반 본문은 JSON. 회원가입·프로필 수정은 multipart이며 `request` 파트의 Content-Type은 application/json이다. 전체 multipart Content-Type과 boundary는 fetch에 맡긴다.
- 응답에 공통 data 래퍼는 없다. 플랜은 `{plans: [...]}`, 카드는 `{cards: [...]}`이며 캐릭터·대화 목록은 배열이다.
- 오류 본문은 `{code, message}`. `ApiError`가 HTTP status와 code·message를 보존한다. 네트워크·시간 초과·취소·설정 누락은 별도 code로 구분한다.
- Access Token은 메모리에만 보관한다. Refresh Token은 기기 암호화 저장소(expo-secure-store)에도 저장해 자동 로그인에 쓴다. 로그인·가입·재발급(회전) 때 덮어쓰고, 로그아웃·탈퇴·재발급 거절(401) 때 지운다. 웹은 저장하지 않는다.
- 앱 시작 시 저장된 Refresh Token이 있으면 시작 화면에서 `/auth/reissue` → `/members/me`(각 8초 제한)로 로그인 상태를 복원한다. 토큰이 거절되면 저장값을 지우고 로그인 화면으로, 네트워크 오류면 저장값을 남겨 두고 로그인 화면으로 간다.
- `401 ACCESS_TOKEN_EXPIRED`일 때만 refreshToken으로 1회 갱신하고 원래 요청을 다시 보낸다. 동시에 만료된 요청은 한 번의 갱신을 공유하며 두 토큰을 교체한다. 생성 실패·타임아웃·5xx에 자동 재전송하지 않는다.
- characterId·messageId·cursor는 서버 숫자 ID의 문자열 표현이다. memberId·cardId의 안전한 숫자 값도 화면 모델에서는 문자열로 바꾼다.
- 캐릭터의 `id`는 API 식별자, `code`는 로컬 시네마 자산 연결용 식별자다. 다른 캐릭터의 자산을 기본값으로 빌려 쓰지 않는다.

## 회원·인증

| 메서드 | 경로 | 요청 | 서버 응답 / 프론트 처리 |
| --- | --- | --- | --- |
| POST | `/auth/signup` | multipart request: email, password, nickname, birthday, agreements | `{member, tokens}` → AuthSession |
| POST | `/auth/login` | email, password | `{member, tokens}`. member는 요약이므로 `/members/me`로 전체 프로필 조회 |
| POST | `/auth/reissue` | refreshToken | accessToken·refreshToken 및 만료 정보. 공통 클라이언트에서 처리 |
| POST | `/auth/logout` | refreshToken + Bearer | 204. 서버 요청 결과와 관계없이 기기 세션 제거 |
| GET | `/members/me` | Bearer | MemberResponse → UserProfile |
| PATCH | `/members/me` | multipart request(선택), profileImage/backgroundImage(선택) | 수정된 MemberResponse |
| POST | `/members/me/withdrawal` | password, confirmActiveSubscription(선택), reason(선택) | 204 후 세션 제거 |
| POST | `/members/me/push-tokens` | `{token, platform: ANDROID\|IOS}` | 204. 로그인·가입·자동 로그인 뒤 FCM 토큰 등록. 같은 토큰이면 서버가 현재 회원으로 옮긴다 |
| DELETE | `/members/me/push-tokens/{token}` | Bearer | 204(없어도 204). 로그아웃 직전에 호출. 탈퇴는 서버가 지운다 |
| GET | `/members/me/notification-settings` | Bearer | `{pushEnabled, proactiveEnabled}` |
| PATCH | `/members/me/notification-settings` | 바꿀 값만 `{pushEnabled}` 또는 `{proactiveEnabled}` | 바뀐 전체 설정. 둘 다 없으면 400 VALIDATION_FAILED |

`tokens`의 accessToken·refreshToken을 보관한다. MemberResponse의 memberId→id, nickname→name, profileImageUrl→avatarImageUri, planCode→membershipTier로 변환한다.
비밀번호는 영문·숫자를 포함한 공백 없는 8~64자, 닉네임은 2~12자다. 생일은 오늘 이전 날짜이며 가입 후 수정하지 않는다.
약관은 TERMS_OF_SERVICE·PRIVACY_POLICY에 각각 실제 게시된 version과 사용자가 선택한 agreed 값을 보낸다. 본문 URL과 버전은 환경변수로 제공하며 값이 없으면 가입 완료를 만들지 않는다.
푸시(S15P31C109-280): pushEnabled는 "새 메시지 수신 알림"(끄면 메시지는 오고 푸시만 안 옴), proactiveEnabled는 "캐릭터 선제 발화 알림"(끄면 선제발화 자체를 안 만듦)이다. 알림 data는 `{conversationId, characterId, messageId}`(문자열)이며 앱은 characterId로 채팅방을 연다.
프로필 수정의 nickname·statusMessage는 생략하면 유지한다. 상태 메시지의 빈 문자열은 삭제다. 사진 삭제는 removeProfileImage/removeBackgroundImage=true이며 기기의 사진 URI를 서버 JSON에 저장하지 않는다.
profileImageUrl·backgroundImageUrl은 이미지 조회 API `GET /images/{키}` 주소다(비공개 저장소, S15P31C109-207). 본인 이미지만 조회되며 Authorization 헤더가 필요하다. 앱은 `useAuthImageSource`로 API 주소의 이미지에만 토큰을 붙이고 `expo-image`로 그린다(S15P31C109-319. `react-native` `Image`는 Android에서 헤더를 싣지 않는다). 키는 사진을 바꿀 때마다 새로 생기므로 같은 주소의 내용은 바뀌지 않는다.

## 캐릭터

| 메서드 | 경로 | 응답 |
| --- | --- | --- |
| GET | `/characters` | CharacterResponse 배열 |
| GET | `/characters/{characterId}` | CharacterResponse |

현재 응답 필드: id, code, groupCode, name, englishName, shortBio, bio, initialMessage, channelPreviewText, themeColor, avatarBg, profileImageUrl.

- groupCode: 소속 그룹 코드(서버 `character_groups.code`, 예: `peachgirls`). 공식 채널 화면은 앱에 직접 넣어 둔 그룹별 정적 페이지라 `src/content/groupChannels.ts`의 `GROUP_CHANNEL_SCREENS`에 적힌 그룹(지금은 peachgirls → PeachGirls)만 연결한다. 프로필의 "채널 바로가기"·소개의 "공식 채널" 버튼은 이 그룹 캐릭터에게만 보이고, 피치걸스 채널의 멤버 목록도 그 그룹 캐릭터만 보여 준다. 관리자가 등록한 다른 IP 캐릭터는 버튼이 없다.
- groupCode를 보내지 않는 예전 서버면(빈 문자열 포함) 그룹을 알 수 없으므로 지금까지처럼 모든 캐릭터에 피치걸스 채널 버튼을 보이고 멤버로 보여 준다.
role·miniImageUrl·introduction은 현재 DTO의 필수가 아니다. 없으면 역할 문구·미니 사진·소개를 임의로 만들지 않는다. 대표 이미지 URL은 화면에서 사용하고 이미지가 없거나 실패하면 이름 첫 글자를 표시한다.
시네마 이미지·표정·애니메이션과 디자인 상수는 로컬에 유지하며 서버 code로 연결한다. 상세 소개 본문·미니 이미지는 대응 API가 없어 기존 로컬 콘텐츠를 유지하며 코드에 API 연결 필수 주석을 남긴다. 숫자 id 대신 code로 해당 로컬 콘텐츠를 선택한다.

### 소개 페이지 갤러리 연결 준비 (2026-11-11)

아래는 프론트가 수신하도록 준비한 제안 형식이다. 현재 백엔드 DTO에는 `galleryImages`가 없으며 백엔드와 계약 확정·구현이 필요하다.

```json
{
  "galleryImages": [
    {
      "id": "101",
      "imageUrl": "https://example.com/api/images/characters/42/gallery/photo-unique.webp",
      "sortOrder": 0,
      "width": 1024,
      "height": 1536
    }
  ]
}
```

- 소개 페이지는 진입 시 `GET /characters/{characterId}`를 조회한다. 캐릭터가 바뀌거나 화면을 떠난 뒤 도착한 응답은 반영하지 않는다. 조회 실패 시 화면에 안내하고 기존 캐릭터 정보와 사진을 유지한다.
- `galleryImages`는 선택 필드이며 누락·null·빈 배열은 기존 서버와 호환된다. 사진의 id·imageUrl은 비어 있지 않은 문자열, sortOrder는 0 이상의 정수다. URL은 HTTP(S)를 사용한다. 잘못된 사진 항목과 중복 ID는 제외하고 sortOrder 오름차순으로 표시한다. 사진 선택 안내는 표시 순서에 따른 번호를 사용한다.
- width·height는 선택 사항이다. 둘 다 양의 정수이면 메타데이터로 보존한다. 소개 페이지 상단은 모든 사진에 동일한 3:4 영역을 사용하고 사진을 영역에 맞춰 채운다.
- 큰 사진을 누르면 페이지와 같은 연한 분홍색 배경의 전체화면 뷰어를 연다. 전체 사진은 잘리지 않도록 표시하며 좌우 스와이프와 하단 썸네일로 이동한다. 닫기 버튼·Android 뒤로가기로 닫고, 마지막으로 본 사진은 소개 페이지에도 반영한다.
- 표시 우선순위는 서버 갤러리 → 캐릭터 code에 해당하는 로컬 목업 갤러리 → profileImageUrl → 이름 첫 글자다. 서버 갤러리 로딩에 실패하면 로컬 대표 사진 또는 이름 첫 글자를 표시한다.
- 로컬 목업은 `assets/characters/gallery/{code}/`의 대표·무대·카페 사진 각 3장이다. `src/assets/characterGallery.ts`에서 연결하며 시네마 자산과 독립적으로 사용한다.
- 서버 사진은 `useAuthImageSource`와 `expo-image`로 표시한다. 앱의 API 이미지 경로에만 토큰을 붙인다. 다른 출처 URL에는 토큰을 보내지 않는다. 토큰이나 사진 URL이 바뀌면 실패했던 이미지도 다시 표시를 시도한다.

## 채팅·검색·주변 대화

| 메서드 | 경로 | 요청 / 응답 |
| --- | --- | --- |
| GET | `/chats` | ChatSession 배열 |
| POST | `/chats/{characterId}` | 대화방 열기 → ChatSession |
| POST | `/chats/{characterId}/messages` | `{text, clientMessageId}` → `{clientMessageId, userMessage, aiMessage}` |
| GET | `/chats/{characterId}/messages` | cursor 또는 after, limit → `{items, nextCursor}` |
| GET | `/chats/{characterId}/messages/search` | q, cursor, limit → `{items, nextCursor}` |
| GET | `/chats/{characterId}/messages/{messageId}/context` | limit(앞뒤 각각, 기본 10, 최대 50) → `{items, previousCursor, nextCursor}` |
| PATCH | `/chats/{characterId}/read` | `{lastReadMessageId}` → `{unreadCount}` |
| POST | `/chats/{characterId}/messages/{messageId}/voice` | 음성 요청(VOICE-1) → `{messageId, voiceState, retryAfterMs?}`. ready 200 / generating 202 |
| GET | `/chats/{characterId}/messages/{messageId}/voice` | 음성 상태(VOICE-2) → `{messageId, voiceState, retryAfterMs?}` |
| GET | `/chats/{characterId}/messages/{messageId}/voice/audio` | 음성 파일(VOICE-3) → `audio/wav` |

- ChatMessage: id, characterId, sender(user/ai), text, createdAt, status(sent), voiceState(none/generating/ready/failed), emotion(선택·null 가능).
- voiceState는 AI 답변의 음성 상태다(S15P31C109-328). 사용자 메시지와 전송 응답의 aiMessage는 항상 none이다. 이력·검색·context·대화 목록은 서버가 저장된 음성 상태를 함께 준다.
- 음성(S15P31C109-315·328): `chatService.requestAudioUrl`이 VOICE-1을 부르고 generating이면 retryAfterMs마다 VOICE-2로 확인해 ready/failed를 돌려준다(최대 200초). ready면 VOICE-3 주소에 Authorization 헤더를 붙인 재생 소스를 함께 주며 `expo-audio`에 그대로 넘긴다. 처음 요청할 때만 오늘 음성 한도를 1회 쓰고, 다시 듣기는 한도를 쓰지 않는다. 오류: 400 `VOICE_NOT_SUPPORTED`, 403 `VOICE_PLAN_REQUIRED`(FREE), 429 `USAGE_LIMIT_EXCEEDED`, 503 `SERVICE_UNAVAILABLE`. 재생 시간(초)은 서버가 주지 않는다.
- 일반 채팅의 음성 버튼은 말풍선 밖 우측 하단(시간 위) 아이콘이며 상태별로 모양이 다르다(MessageBubble `VoiceButton`). 시네마 모드 음성 버튼은 아직 숨김이다(313에서 정리).
- emotion은 neutral/happy/shy/worried/surprised이며 실제 DTO의 추가 필드를 보존한다.
- 캐릭터 이벤트 공지(S15P31C109-418·419): ChatMessage의 `event`는 관리자가 등록한 공지(음원·뮤직비디오 발매 등)면 `{ link: { url, label } | null }`, 일반 메시지는 `null`이다(필드가 없는 예전 서버도 null로 읽는다). 공지는 캐릭터 대화와 구분해 말풍선 위에 "이벤트 공지" 표시(바탕 없이 종 아이콘과 글씨만)와 분홍 테두리를 붙이고, 음성 버튼을 숨기며, `link`가 있으면 말풍선 안 본문 아래의 테두리 없는 연분홍 버튼을 눌러 `Linking.openURL`로 연다(`components/chat/EventNotice`). 시네마 모드도 화자 이름 옆 공지 표시·링크 버튼, 음성 버튼 없음. 링크는 `https://`이고 버튼 문구가 있을 때만 쓰며, 모양이 이상하면 링크만 빼고 공지 표시는 유지한다. 공지 본문은 관리자가 쓴 그대로 보여 준다(답변용 `assistantText` 정리를 하지 않는다). 공지 메시지에 음성을 요청하면 서버가 400 `VOICE_NOT_SUPPORTED`로 거절한다.
- 전송 text는 최대 500자, clientMessageId는 필수·최대 100자다. 명시적 재시도에도 원래 clientMessageId와 본문을 재사용한다.
- 전송·재시도 성공 시 userMessage·aiMessage를 모두 화면에 반영하고 임시 사용자 메시지 ID를 서버 ID로 즉시 교체한다. 이후 이력 조회 실패가 전송 성공 결과를 취소하지 않는다.
- 채팅 목록은 GET /chats가 반환하는 최근 대화순과 대화방 목록을 따른다. 아직 열지 않은 캐릭터는 캐릭터 목록에서 대화를 시작할 수 있다.
- 채팅 목록의 진입 조회·새로고침은 공통 요청 순번으로 최신 요청의 결과·오류·로딩 상태만 반영한다. 화면을 떠나면 진행 중인 요청의 화면 반영을 무효화한다.
- 시네마는 기존 로컬 이미지·수동 표정 선택 방식을 유지한다. AI 응답의 emotion과 시네마 표정은 아직 자동 연결하지 않는다.
- 현재 전송 응답에는 remainingQuota가 없다. 고정 잔여량을 표시하지 않는다.
- 검색은 본문 부분 일치·영문 대소문자 무시이며 서버가 앞뒤 공백을 제거한다. 결과는 최신순을 유지한다. 공백 검색어는 INVALID_REQUEST이며 방이 없으면 빈 items다.
- 검색·이력 limit은 기본 20, 최대 50이다. nextCursor가 null이면 해당 방향의 끝이다.
- 이력은 최신 구간을 조회해도 items가 오래된 순이다. cursor는 이전 구간, after는 이후 구간이며 동시에 보내지 않는다.
- context는 선택한 메시지와 앞뒤 limit개를 오래된 순으로 반환한다. 앞·뒤 개수를 따로 보내지 않는다. 다른 회원·차단 메시지·없는 방은 NOT_FOUND다.
- context.previousCursor는 이력의 cursor로, context.nextCursor는 이력의 after로 전달한다. after 조회의 nextCursor는 다시 after로 사용한다.
- 차단 메시지는 모든 목록에서 제외된다. 입력 차단은 MESSAGE_BLOCKED, 출력 차단은 AI_REPLY_BLOCKED 등 백엔드 오류 코드로 처리하며 앱이 임의의 AI 답변을 생성하지 않는다.
- 409 `CHAT_PROACTIVE_IN_PROGRESS`(캐릭터가 먼저 말을 거는 중)는 "입력 중" 표시를 둔 채 3초마다 같은 clientMessageId로 자동 재전송한다(최대 12회). 성공 뒤 이력 조회로 그사이 저장된 선제발화 메시지도 함께 보인다. 409 `CHARACTER_HIDDEN`은 아래 "숨긴 캐릭터의 대화방"을 따른다. 다른 409·오류는 기존처럼 실패 표시와 재전송 버튼이다.
- 입력 차단 공지는 서버의 오류 message를 캐릭터 쪽 말풍선으로 표시한다. 공지는 열린 채팅방의 로컬 표시용이며 서버 대화 이력으로 저장하지 않는다. 통신 오류는 입력창 위 오류 안내로 구분한다.

### 숨긴 캐릭터의 대화방 (S15P31C109-404·405)

관리자가 캐릭터를 숨기면 `GET /characters` 목록에서 빠지고 `GET /characters/{characterId}`는 404다. 회원의 기존 대화방은 지우지 않고 읽기 전용으로 남긴다.

- ChatSession: characterId, characterName, characterProfileImageUrl, characterHidden, lastMessage, unreadCount, updatedAt. `GET /chats`와 `POST /chats/{characterId}`가 같은 형식이다.
  - characterName·characterProfileImageUrl(대표 사진 = 갤러리 1순위, 없으면 null)은 캐릭터 목록에 없는 숨긴 캐릭터의 대화방을 그리기 위한 값이다. characterHidden이 true면 숨긴 캐릭터다.
  - 숨김 기능이 없는 서버는 세 필드를 보내지 않는다. 앱은 이름·사진 null, 숨김 false로 읽는다. 값이 있는데 형식이 틀리면 INVALID_RESPONSE다.
- 서버 동작
  - `POST /chats/{characterId}`: 숨긴 캐릭터라도 대화방이 있으면 그대로 연다. 대화방이 없으면 409 `CHARACTER_HIDDEN`.
  - 이력·검색·context·읽음 처리는 숨긴 캐릭터도 된다.
  - 메시지 전송: 409 `CHARACTER_HIDDEN`("지금은 대화할 수 없는 캐릭터입니다."). 서버에 저장되지 않는다.
  - 음성: 이미 만든 음성은 다시 들을 수 있고, 새로 만들기만 409 `CHARACTER_HIDDEN`.
  - BGM: 409 `CHARACTER_HIDDEN`.
- 앱 동작
  - 대화 목록: 숨긴 캐릭터의 대화방을 남기고 "대화 종료" 표시를 붙인다. 아바타를 눌러도 프로필로 가지 않는다.
  - 대화방: 입력창 자리에 "더 이상 대화할 수 없는 캐릭터예요" 안내를 둔다. 보내기·재전송·BGM·프로필 이동은 막고, 지난 대화 읽기·검색·이미 만든 음성 듣기는 된다. 쓰던 초안은 지우지 않는다.
  - 대화방을 연 사이에 숨겨져 전송이 409 `CHARACTER_HIDDEN`이면 말풍선을 지우고 글을 입력창으로 되돌린 뒤 읽기 전용으로 바꾼다. 재전송·새 음성 요청 중이면 실패 표시를 남기고 읽기 전용으로 바꾼다.
  - 캐릭터 목록에도 숨긴 캐릭터에도 없는 대화방(푸시 알림으로 바로 연 경우 등)은 `POST /chats/{characterId}`로 확인한다. 숨긴 캐릭터면 읽기 전용으로 열고, 아니면 캐릭터 목록을 다시 받는다.
  - 프로필·소개 화면: 상세가 404면 "지금은 볼 수 없는 캐릭터예요" 안내 후 돌아가고 캐릭터 목록을 다시 받는다.
  - 대화방 설정의 방 이름·배경·나가기는 기기에만 저장하는 값이라 숨긴 캐릭터도 바꿀 수 있다.
  - 숨김이 풀리면 다음 대화 목록 조회나 대화방 열기 응답에서 characterHidden이 false로 와 원래대로 돌아온다.

ChatSearchModal은 서버 검색을 사용한다. 검색어가 바뀌면 이전 요청을 취소하고 늦게 도착한 결과를 무시한다. 이미 불러온 결과는 스크롤만 하고, 없는 결과는 context로 메시지 창을 교체한다. 이전·이후 페이지는 중복 ID를 제거해 앞·뒤에 붙인다.

## 플랜·구독·결제·카드

| 메서드 | 경로 | 요청 / 응답 |
| --- | --- | --- |
| GET | `/plans` | `{plans: [{planCode, name, monthlyPrice, limits}]}` |
| GET | `/subscriptions/me` | planCode, status, startedAt, expiresAt, autoRenew, nextBillingAt, card |
| POST | `/payments/orders` | `{planCode}` → orderId, orderName, planCode, amount, customerKey |
| POST | `/subscriptions` | 저장 카드: `{orderId, cardId}` / 새 카드: `{orderId, customerKey, authKey}` |
| POST | `/subscriptions/me/cancel` | 본문 없음 → 현재 구독 상태 |
| GET | `/cards` | `{cards: [{cardId, company, maskedNumber, inUse}]}` |
| DELETE | `/cards/{cardId}` | 204 |

플랜 가격·한도는 서버 응답에서 화면 문구로 변환한다. 존재하지 않는 혜택이나 잔여량을 추가하지 않는다.
구독 화면(Subscription)은 플랜 목록만 보여 주고, 유료 플랜을 고르면 결제 수단 선택 화면(SubscriptionCheckout)으로 이동한다.
- 저장 카드: 확인 창 후 주문 생성 → `POST /subscriptions {orderId, cardId}`. 토스 창은 열지 않는다(서버가 빌링키로 결제).
- 새 카드: 주문 생성 → 주문의 customerKey로 토스 카드 등록창(WebView, JS SDK v2 `requestBillingAuth`)을 연다 → 성공 주소의 authKey로 `POST /subscriptions {orderId, customerKey, authKey}`. authKey는 한 번만 쓰며, 다시 시도는 새 주문부터 한다. 인증값을 임의로 만들지 않는다.
- 토스 클라이언트 키는 `EXPO_PUBLIC_TOSS_CLIENT_KEY`(API 개별 연동 키 `test_ck_`/`live_ck_`, 결제위젯 키 아님). 비어 있으면 새 카드 결제를 숨긴다.
- 구독 시작 요청은 60초까지 기다린다(서버가 토스에 빌링키 발급·결제를 차례로 요청).

| 응답 | 앱 처리 |
| --- | --- |
| 402 `PAYMENT_FAILED` | 카드 거절 안내. 다른 카드로 새 주문부터 |
| 502 `PG_UNAVAILABLE`, 시간 초과, 연결 끊김 | "결제 확인 중" 안내 후 구독 화면으로. 바로 재결제를 유도하지 않는다(서버가 40분 뒤부터 결과 반영, 233). 앱이 켜져 있는 동안 50분간 구독 화면에 안내와 상태 재확인 버튼을 둔다 |
| 409 `ALREADY_SUBSCRIBED` | 안내 후 구독 화면으로 돌아가 현재 상태를 다시 조회 |
| 400 `VALIDATION_FAILED`(주문 30분 만료·결제 정보 불일치), 404 `ORDER_NOT_FOUND` | 처음부터 다시 시도 안내 |
| 등록창 취소(`PAY_PROCESS_CANCELED`·`USER_CANCEL`) | 안내 없이 닫고 결제 수단 선택 화면 유지 |
해지는 자동 갱신을 취소하며 남은 유료 기간의 planCode를 FREE로 덮어쓰지 않는다. 실제 반환된 상태를 따른다. 카드 inUse=true이면 삭제 제한이 있을 수 있으며 서버 오류를 그대로 표시한다.

## 공통 및 아직 없는 앱 API

`GET /health`는 healthService.check()에서 인증 없이 호출한다.
사용자 지침: API가 있는 기능은 실제 HTTP로 연결한다. API가 없는 화면은 기존 하드코딩·목업 동작을 유지하고 `이 페이지는 API 연결 필수` 주석을 남긴다. 목업 결과는 실제 서버 저장·결제가 아니며 임의의 API 경로를 호출하지 않는다.

| 항목 | 처리 |
| --- | --- |
| 오늘 사용량 `/subscriptions/me/usage` | 현재 구현 없음. 고정 잔여량 제거 |
| 결제 이력 `GET /payments` | 현재 컨트롤러 없음. 기존 목업 내역 유지·API 연결 필수 주석 |
| 대화 초기화 | 현재 채팅 API에 해당 경로 없음. 실제 서버 동작을 추가하지 않음 (TTS는 위 채팅 절의 음성 API로 연결됨) |
| 공지·FAQ·1:1 문의·공식 채널 게시글 | 기존 하드코딩 화면과 데이터 유지·API 연결 필수 주석 |
| 서버 알림 선호도·FCM 기기 등록 | 알림 설정은 기존 로컬 시연 동작 유지·API 연결 필수 주석. 실제 서버 저장·푸시 등록 아님 |
| 기억 관리·FastAPI `/chat`, `/memory/*` | 서버 내부 API. 앱에서 직접 호출하지 않음 |

공식 채널의 기존 정적 브랜드 소개·공식 SNS 링크·영상은 API 응답을 가장하는 목업 데이터와 구분해 유지한다.
