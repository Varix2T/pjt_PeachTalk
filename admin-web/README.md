# 피치톡 관리자 웹

관리자가 캐릭터·회원·대화·구독·선제발화 현황을 보는 웹 화면이다. React 정적 파일로 빌드해 nginx가 `/admin`으로 서빙한다.
전체 구성은 `docs/architecture/architecture_latest.md`의 주요 흐름 5, 작업 범위는 Jira 에픽 S15P31C109-335를 본다.

- 기술: Vite + React + TypeScript + Ant Design (화면 부품) + React Router (주소별 화면 전환)
- 호출하는 API: 메인 API의 `/api/auth/*`(로그인·재발급·로그아웃)와 `/api/admin/**`(관리자 전용)

## 실행

Node 24 기준. 메인 API가 `http://localhost:8080`에 떠 있어야 로그인된다 (`backend/README.md` 참고).

```bash
npm install
npm run dev      # http://localhost:5173/admin/
```

| 명령 | 하는 일 |
| --- | --- |
| `npm run dev` | 개발 서버. `/api` 요청을 메인 API로 넘겨 준다 |
| `npm run build` | 타입 검사 후 `dist/`에 정적 파일 생성 |
| `npm run test` | 단위 테스트 (Vitest) |
| `npm run lint` | 코드 검사 (oxlint) |

메인 API 주소가 다르면 `.env.example`을 `.env`로 복사해 `API_PROXY_TARGET`을 바꾼다. 이 값은 개발 서버에서만 쓰이고 빌드 결과에는 들어가지 않는다.

## 관리자 계정 만들기

관리자 지정 화면은 없다. 앱에서 가입한 계정의 역할을 DB에서 직접 바꾼다.

```sql
UPDATE members SET role = 'ADMIN' WHERE email = '관리자로 쓸 계정 이메일';
```

로컬 DB라면 저장소 최상위에서 다음처럼 실행한다 (서비스 이름·DB 계정은 `infra/compose.local.yaml`의 로컬 전용 값).

```bash
docker compose -f ./infra/compose.local.yaml exec db psql -U peachtalk -d peachtalk -c "UPDATE members SET role = 'ADMIN' WHERE email = '...';"
```

이미 로그인해 둔 토큰에는 예전 역할이 들어 있으므로, 역할을 바꾼 뒤에는 다시 로그인한다.
관리자 권한을 회수할 때는 `role`을 `MEMBER`로 되돌린다. 메인 API가 요청마다 DB를 다시 보므로 바로 막힌다.

## 구조

```
src/
├── main.tsx              # 시작점
├── App.tsx               # 주소별 화면 연결 (라우터)
├── api/
│   ├── client.ts         # 메인 API 호출 공통 코드: 토큰 붙이기, 만료 시 재발급, 오류 형식
│   └── auth.ts           # 로그인·로그아웃
├── auth/
│   ├── session.ts        # 로그인 정보 보관 (sessionStorage)
│   ├── AuthProvider.tsx  # 로그인 상태를 화면 전체에 공유
│   ├── useAuth.ts        # 화면에서 로그인 상태를 꺼내 쓰는 함수
│   └── RequireAdmin.tsx  # 관리자가 아니면 로그인 화면으로 보냄
├── layout/
│   ├── AdminLayout.tsx   # 왼쪽 메뉴 + 위쪽 바 + 가운데 화면
│   └── menu.tsx          # 메뉴 목록
├── format.ts             # 화면 표시용 변환 (시각을 한국 시간으로)
├── index.css             # 공통 스타일 (여백, 막대 그래프의 마우스·키보드 반응)
└── pages/                # 화면. 캐릭터 목록·등록·수정(Characters*, CharacterCreate*, CharacterEdit*. 등록·수정이 같이 쓰는 입력칸은 CharacterFields, 입력 규칙은 characterForm. 수정 화면의 사진 관리 서랍은 CharacterImagesDrawer, 그 규칙은 characterImages, 포토카드 서랍은 CharacterPhotocardsDrawer, 이벤트 메시지 서랍은 CharacterEventsDrawer·characterEvents, 토큰을 붙여 사진을 그리는 부품은 AuthImage), 회원 목록·상세(Members*, MemberDetail*), 대화 보기(ConversationPage), 구독·결제(SubscriptionsPage. 결제의 환불 표시 규칙은 paymentRefund), 선제발화 계획·발송 내역(ProactivePlansPage), 대시보드(DashboardPage). HorizontalBars는 가로 막대 그래프(라이브러리 없이 CSS로 그림), usePagedList는 한 쪽씩 받아 오는 목록의 공통 처리, useFitPageSize는 창 높이에 맞는 한 쪽 줄 수 계산
```

기능별 API 호출은 `api/` 아래에 파일을 하나씩 둔다 (예: `api/characters.ts`).

화면을 추가할 때: `pages/`에 페이지를 만들고 → `App.tsx`에서 해당 경로의 `PreparingPage`를 바꾼다 (새 메뉴면 `layout/menu.tsx`에도 한 줄). API는 `api/client.ts`의 `api()`로 부른다.

## 동작 규칙

- 화면 배치(S15P31C109-363): 화면 전체가 브라우저 창 높이에 맞고 **페이지 스크롤이 없다.** 왼쪽 메뉴 맨 아래에 관리자 이름·로그아웃이 있고 위쪽 바는 없다. 각 화면은 가운데 영역(`admin-content`, 세로 flex) 안에 제목 줄(`page-head`)과 남는 높이를 채우는 영역(`fill`)을 둔다. 목록은 `useFitPageSize`로 창 높이에 맞는 줄 수만 한 쪽에 보여 주고(표는 `size="small"`, 칸 안 줄바꿈 없음), 스크롤이 있는 곳은 대화 보기의 대화 상자 안쪽뿐이다(긴 글 입력칸은 입력칸 안에서 내려 본다). 창이 아주 작을 때(높이 560px 이하 또는 너비 900px 이하)만 안전장치로 가운데 영역이 스크롤된다. 새 화면도 이 구조를 따른다.
- 로그인: 앱과 같은 `POST /api/auth/login`을 쓴다. 응답의 역할이 `ADMIN`이 아니면 바로 로그아웃시키고 들어가지 못하게 한다. 화면에서 막는 것은 편의이고, 실제 차단은 메인 API가 `/api/admin/**`에서 한다 (S15P31C109-329).
- 로그인 정보는 `sessionStorage`에 둔다. 새로고침은 유지되고 탭을 닫으면 로그아웃된다.
- 캐릭터 사진(S15P31C109-360): 캐릭터 수정 화면 제목 줄의 "관리" 메뉴 → "사진 관리"로 서랍을 연다. 사진은 폼의 "저장"과 따로 움직인다.
  - 올리기(갤러리 추가·배경 바꾸기)는 고르는 즉시 서버에 저장된다. PNG·JPEG 5MB 이하만 화면에서도 미리 거른다.
  - 갤러리 순서 바꾸기(←/→)·삭제·배경 삭제는 서랍 안에서만 바뀌고, 서랍의 "사진 저장"을 눌러야 서버에 반영된다(`PUT .../images`). "되돌리기"는 마지막으로 저장된 상태로 돌린다. 저장하지 않고 닫으면 확인 창을 띄운다.
  - 갤러리 첫 사진이 대표 사진(앱의 프로필·목록 사진)이다. 배경 사진은 앱 프로필 화면의 배경이고, 없으면 앱은 기본 배경을 보여 준다.
  - 사진은 비공개라 `<img src>`로 바로 못 그린다. `AuthImage`가 `apiImage()`(`api/client.ts`)로 토큰을 붙여 받아 화면에 그린다. 응답의 사진 주소가 다른 주소(서버 `STORAGE_BASE_URL`)로 와도 경로(`/api/images/...`)만 떼어 같은 주소의 `/api`로 부른다.
- 포토카드(S15P31C109-381): 캐릭터 수정 화면 제목 줄의 "관리" 메뉴 → "포토카드"로 서랍을 연다(`CharacterPhotocardsDrawer`, API는 `api/photocards.ts`). 서랍을 열 때마다 서버에서 다시 읽는다.
  - 등급 확률: 등급마다 %를 넣고 "확률 저장"을 누른다. 합계가 100%일 때만 버튼이 눌린다. 합계는 소수 오차를 피하려고 0.01% 단위 정수로 더한다.
  - 카드 추가: 등급을 고르고 사진을 고르면 바로 등록된다. 등급 변경·삭제도 바로 서버에 반영된다(따로 저장 버튼 없음).
  - 회원이 한 명이라도 얻은 카드는 삭제 버튼이 꺼진다. 확률을 정하지 않은 캐릭터는 "지급되지 않습니다" 경고를 보여 준다.
- 이벤트 메시지(S15P31C109-419, API 418): 캐릭터 수정 화면 제목 줄의 "관리" 메뉴 → "이벤트 메시지"로 서랍을 연다(`CharacterEventsDrawer`, 계산은 `characterEvents`, API는 `api/characterEvents.ts`). 정한 시각에 그 캐릭터와 대화방이 있는 회원 모두에게 관리자가 쓴 문구를 캐릭터 메시지로 보낸다(보내는 것은 배치 서버, 앱에는 "이벤트 공지" 표시).
  - 목록은 보낼 시각 최신순이고, 이벤트마다 상태(보낼 예정·보내는 중·보냄·취소)와 보내기 시작한 뒤의 받을 회원 수·보냄·남음·실패를 보여 준다.
  - 등록·수정은 창에서 한다: 제목(관리용)·보낼 내용(`{닉네임}`은 회원 닉네임으로 바뀌고, 예시 닉네임으로 미리 보기)·링크 주소와 버튼 문구(선택, 둘 다 넣거나 둘 다 비움, `https://`만)·보낼 시각. 보낼 시각은 관리자 PC 시간대와 관계없이 **한국 시간**으로 입력·표시하고 `+09:00`을 붙여 보낸다. 수정은 바뀐 값만 보낸다.
  - 보낼 예정일 때만 수정·취소 버튼이 있다. 삭제는 없다. 숨긴 캐릭터는 등록·수정 버튼이 꺼진다(취소는 된다).
- 대화 보기(S15P31C109-341): 이벤트 메시지로 보낸 메시지에는 "이벤트 공지 · 제목" 태그를 붙인다(418).
- Access Token(30분)이 만료돼 401 `ACCESS_TOKEN_EXPIRED`를 받으면 `POST /api/auth/reissue`로 재발급하고 원래 요청을 한 번 다시 보낸다. 서버가 Refresh Token도 새로 주므로(회전) 재발급은 동시에 한 번만 돈다. 재발급에 실패하면 로그인 화면으로 돌아간다.

## 배포

- 기준 경로는 `/admin/` (`vite.config.ts`의 `base`). 빌드 결과는 `dist/`.
- 화면 주소(`/admin/members` 등)는 브라우저 안에서만 바뀌므로, 서버는 `/admin/` 아래에서 파일이 없는 주소를 `index.html`로 돌려줘야 새로고침해도 열린다.
- 서버에 올릴 때 필요한 것(빌드·nginx 요구·정상 판정)은 [배포 인수 자료](docs/deploy-handoff.md)에 있다.
