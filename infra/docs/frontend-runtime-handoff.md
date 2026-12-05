# 프론트엔드 배포 입력 인수 [S15P31C109-158]

## 모바일 인수 현황 — 2026-11-06

아래는 Android 서버 연결 APK v6의 작업 기록이다. 이전 인수 기록의 전역 `useMock` 설명은 당시 코드 기준이다. 이번 문서 대조 기준인 dev `1ea2463`의 `apiConfig.ts`에는 그 스위치가 없으며, v6에서 확인한 실제 연동 범위는 로그인·채팅이다.

- **서버 주소:** 빌드할 때 `frontend/.env`의 `EXPO_PUBLIC_API_BASE_URL`에 운영 HTTPS 주소를 `/api`까지 포함해 주입한다. v6는 v5의 서버 연결 설정을 재사용했고, APK 번들에서 운영 주소가 포함된 것을 확인했다. 로컬과 운영 전환 시 해당 환경의 주소로 바꿔 APK를 다시 빌드한다. 환경변수 이름은 [예시 파일](../../frontend/.env.example)을 참고한다.
- **빌드:** 기준 소스는 `131460b459bd273a052fbcf02130f5d3f51a0b42`의 `frontend/`이다. 당시 작업본의 `src/utils/assistantText.ts`, `src/services/chatApi.ts`, `tests/assistantText.test.cjs` 변경을 얹고 `app.json`의 Android `versionCode`를 6으로 설정했다. 동일 APK 재현에는 당시 변경본과 서명 환경이 필요하다.
- **실행 순서:** `frontend/`에서 `npm ci`, `npm run typecheck`, `npm test`, `npx expo prebuild --platform android --no-install`을 실행했다. 이어 `frontend/android/`에서 기존 릴리스 서명 설정을 사용해 `gradlew.bat :app:assembleRelease`로 빌드했다. 산출물은 `android/app/build/outputs/apk/release/app-release.apk`이며 배포 파일명은 `peachtalk-server-1.0.0-v6.apk`다.
- **검증 기록:** 타입 검사와 프론트 테스트 70개가 통과했고, Gradle 릴리스 빌드·v5와 동일한 서명·APK SHA-256을 확인했다. 채원이 Android 실기기에서 운영 로그인과 실제 채팅을 확인했다. 이번 문서 갱신은 기존 검증 기록을 옮긴 것이다.
- **개발 중·후속 검증:** 회원 프로필·배경 이미지, 캐릭터 프로필 이미지 표시, 캐릭터 TTS 음성 재생은 개발 중이다(채원 확인). 각 기능이 준비되면 해당 화면과 테스트 데이터로 검증한다. APK v3의 캐릭터 이미지 주소 `null`은 URL 미등록 사례이며 회원 이미지 S3 저장·조회 검증과는 별개다.

[아키텍처 v5](../../docs/architecture/architecture_latest.md)에서 회원 프로필·배경 이미지는 Spring 메인 API가 S3에 저장하고 앱은 반환된 URL을 표시한다. 운영 경로를 검증하려면 S3 권한·버킷·조회 경로와 서버 설정이 필요하다. 로컬의 `STORAGE_TYPE=fake`는 S3 없이 실행할 수 있다. 음성은 FastAPI의 TTS 합성, mp3 S3 저장, 앱에서 재생할 URL 전달과 재생 검증이 필요한 후속 범위다. S3 권한·구성은 183·185번, 실제 기능 연동은 175번(회원 이미지)·176번(TTS)에서 추적한다.

[158번 Jira](https://ssafy.atlassian.net/browse/S15P31C109-158)의 모바일 주소 적용·빌드 근거와 실기기 로그인·텍스트 채팅 결과를 확보했다. 이미지·음성 실행 자료는 기능 개발 후 확보하고 검증한다. 이 문서가 병합되면 모바일 실행 환경 인수 범위는 완료 처리할 수 있다.

## 기존 인수 기록

- 최신 동기화·대조: 2026-10-26, dev 758641d. 최초 인수 기록은 2026-10-22의 dev 5e44ab7, frontend/ 마지막 변경 1962948 기준이다.
- Jira: [S15P31C109-158](https://ssafy.atlassian.net/browse/S15P31C109-158), [관리자 웹 인수 160번](https://ssafy.atlassian.net/browse/S15P31C109-160). 기존 65번에서 범위를 분리했으며 MR !51과 기존 브랜치·커밋 이력은 유지한다. 인프라는 산출물 제공 환경·서버 주소 전달을 맡으며 FE 화면·라우팅·API 클라이언트는 구현하지 않는다.
- 66번의 전체 서비스 목록은 [MR !50](https://lab.ssafy.com/s15-final/S15P31C109/-/merge_requests/50)을 재사용한다. 이 문서는 158·160번 관리자 웹/모바일 배포 입력의 출처와 부족한 내용만 정리한다.
- 현재 참조는 [Jira 스토리 기준](jira-story-map.md)을 따른다. MR !51은 dev에 병합됐다. 아래 최신 dev 대조 절과 리뷰 준비 기록은 병합 전 수행 이력이며 실제 배포 입력 수령·서버 연결 완료로 해석하지 않는다.
- 이번 확인은 정적 검토다. 앱 빌드·실행·주소 변경·서버 접속·Nginx 구성은 하지 않았다.

## 최신 dev 대조 — 2026-10-26

- 최신 dev 758641d를 MR !51 작업 브랜치에 반영하고 10월 22일 개발 로그 충돌에서 원래 MR 기록과 dev 기록을 모두 보존했다. dev로의 병합은 수행하지 않았다.
- frontend/.env.example·apiConfig.ts·API 연동 가이드·package.json을 다시 대조했다. EXPO_PUBLIC_API_BASE_URL과 기본 Mock 사용·실제 HTTP 구현 필요의 구분은 유지된다. 앱에 비밀값을 넣지 않는다.
- 모바일 환경 적용 안내는 158번, 관리자 웹 산출물·라우팅 또는 배포 제외 합의는 160번에서 추적한다. 아래 미수령 기록을 이번 동기화만으로 인수 완료 처리하지 않는다. 실제 코드·담당자 자료가 공유되면 먼저 대조한다.
- 아래 원격 브랜치 조사 결과는 최초 확인일의 기록이다. 이번에는 별도 비공개/로컬 작업 상태를 추측하지 않으며 앱 빌드·API 호출·서버 설정을 실행하지 않았다.

## 확보한 정보 — 재질문하지 않을 항목

| 항목 | 기존 자료로 확인한 내용 | 출처 |
| --- | --- | --- |
| 모바일 코드·도구 | frontend/, Node.js 22.13 이상, Expo ~57.0.0·React Native 0.86.3·React 19.2.3 | [실행 안내](../../frontend/docs/README.md), [package.json](../../frontend/package.json), package-lock.json |
| 개발 실행 | frontend/에서 npm.cmd ci, npm.cmd run start, 다른 네트워크는 npx.cmd expo start --tunnel, Android 개발 실행 npm.cmd run android | 실행 안내. 개발 서버 실행이며 관리자 정적 빌드 명령이 아님 |
| 검사 | npm.cmd run typecheck, package.json의 doctor | 실행 안내·package.json. 이 작업에서 실행하지 않음 |
| 모바일 API 주소 입력 | EXPO_PUBLIC_API_BASE_URL을 apiConfig.ts가 읽으며 기본 예시는 https://api.example.com/api | [.env.example](../../frontend/.env.example), [apiConfig.ts](../../frontend/src/services/apiConfig.ts). 예시 도메인은 실제 서버 주소가 아님 |
| URL 경로 | Base URL에 /api 포함, API 계약의 개별 경로는 /api를 제외한 상대 경로 | [API 계약 2절](../../frontend/docs/api/API_CONTRACT.md). /api를 중복 붙이지 않도록 기존 계약을 사용 |
| 공개 변수 | .env.example은 앱에 포함되는 공개 변수라고 명시하며 비밀값 입력 금지 | .env.example. 앱에 DB·Redis·GMS 키를 전달하지 않음 |
| 현재 API 연동 상태 | useMock=true, authService 등 HTTP 호출은 주석 예시. useMock=false만으로 실제 연동되지 않음 | [연동 가이드](../../frontend/docs/api/API_INTEGRATION_GUIDE.md), apiConfig.ts·authService.ts. FE 구현 상태이며 인프라가 대신 수정하지 않음 |
| 관리자 웹 방향 | React 정적 파일을 Nginx /admin으로 제공, 관리자 웹은 메인 API 호출 | [최신 아키텍처 v4](../../docs/architecture/architecture_latest.md). 빌드 결과 인수와 구분 |
| 담당 범위 | FE 골조 우희연, 관리자 페이지 오양호. 각 기능 담당자가 필요한 화면 작성 | [팀 담당표](../../docs/team.md). 관리자 자료는 해당 담당자 기준으로 취합 |

## 저장소에서 확보하지 못한 배포 입력

| Jira 요구 | 현재 상태 | 담당·다음 처리 |
| --- | --- | --- |
| 관리자 웹 제공 범위 | 이번 최초 배포 포함/후속 제외 합의 미수령 | 관리자 웹 담당자에게 포함 여부 확인. 후속이면 제외 합의를 기록하며 임의 제외하지 않음 |
| 관리자 웹 코드·빌드 절차·산출물 | 최신 dev 트리와 현재 원격 브랜치 목록에서 별도 관리자 코드/빌드 산출물 안내를 확인하지 못함. frontend/package.json에는 웹 정적 빌드 명령 없음 | 제공 시 코드 경로·커밋·도구/빌드 명령·산출물 폴더를 인수. 저장소 미확인만으로 미구현이라 단정하지 않음 |
| /admin 배포·라우팅 | 아키텍처의 경로 방향만 확보. 정적 자원 기준 경로·하위 화면 직접 접속/새로고침 처리 요구는 미수령 | 산출물·FE 라우팅 요구 수령 후 Nginx 연결 구성. 모바일 Expo 산출물을 관리자 웹으로 임의 사용하지 않음 |
| 모바일 로컬·공용 환경 구분 | 동일 공개 변수로 주소 입력하는 코드는 확보. 실제 환경별 주소와 적용 안내는 없음 | 인프라가 서버 진입 주소 확정 후 전달하고 FE 담당자가 기존 설정에 맞는 적용·전환 방법을 관련 README에 기록. 신규 설정 체계를 임의 추가하지 않음 |

- 현재 공개 원격 브랜치 목록에는 별도 관리자 웹 작업 브랜치를 확인하지 못했다. 로컬/외부 저장소 작업 유무를 추측하지 않는다.
- API HTTP 구현·Mock 해제 작업은 FE 담당 범위다. 실제 API 연동 성공 자체를 158·160번의 새 인수 완료 조건으로 요구하지 않는다.
- APK 빌드/서명 체계·스토어 출시는 이번 Jira 작업 내용에 추가하지 않는다. 관리자 웹 코드를 인프라에서 새로 만들거나 Expo web 변환을 임의 선택하지 않는다.

## 추후 질문 취합용 — 지금 전달하지 않음

1. 관리자 웹은 이번 최초 배포에 포함하나요? 포함한다면 코드 경로·빌드 명령·산출물 폴더와 /admin 하위 경로 요구를 관련 README로 전달받는다. 후속이라면 이번 배포 제외 합의를 받는다.
2. 모바일 API 주소 변수는 확인했으므로 재질문하지 않는다. 로컬·공용 서버 주소가 정해진 뒤 기존 EXPO_PUBLIC_API_BASE_URL을 환경별로 적용하는 안내만 보완받는다. 서버 주소 제공은 인프라 담당이다.

채원 방침에 따라 다른 티켓 질문과 합쳐 전달한다. Batch는 이미 문의한 항목으로 재질문하지 않으며 이번 작업에서 담당자 메시지를 보내지 않았다.

## 완료 기준 대조

Jira 완료 기준: "관리자 웹 제공 범위·빌드 절차·경로와 모바일 API 주소 설정 방법을 기록한다. 관리자 웹이 후속 범위라면 이번 배포 대상에서 제외하는 합의를 남긴다."

- 모바일 주소 설정 코드·실행 자료는 인수했고 위에 출처를 기록했다. 실제 환경별 주소와 안내는 미확정이다.
- 관리자 웹 제공 범위·빌드 절차·산출물/라우팅 또는 후속 제외 합의는 기존 미수령 항목이며 160번에서 확인한다. 모바일 입력은 158번으로 분리해 각 완료 기준으로 판단한다.
- 실제 산출물·경로 확보 후 Nginx를 구성한다는 Jira 의존성을 따른다. 현재는 추가 Nginx/Compose 파일을 만들지 않는다.
- MR !51은 인수 상태 기록·최신 dev 반영·충돌 해결 검토를 마쳐 리뷰 가능한 상태로 전환했다. 담당자 자료/범위 합의는 158·160번에서 계속 인수하며 준비된 문서 MR과 실제 인수 완료를 구분한다. dev 병합과 Jira 상태 변경은 수행하지 않는다.
