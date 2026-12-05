# 프론트 API 네이밍·변환 규칙

갱신: 2026-11-03. [API 계약](API_CONTRACT.md)의 실제 backend DTO를 기준으로 한다.

## 코드와 통신

| 대상 | 규칙 |
| --- | --- |
| TypeScript 변수·함수·필드 | camelCase |
| React 컴포넌트·타입 | PascalCase |
| 앱↔Spring Boot JSON·쿼리 | 실제 camelCase DTO 그대로 |
| Spring Boot↔FastAPI /chat | 현재 계약은 camelCase. 앱이 직접 변환하거나 호출하지 않음 |
| FastAPI Python·기억 모듈 내부 필드 | 각 내부 스키마를 따름. 앱용 계약으로 추측하지 않음 |
| DB 열 | 기존 snake_case 유지. 앱 공개 DTO와 분리 |

모델·DB·화면에서 같은 의미라도 이름과 형태가 다를 수 있다. 변환은 src/services에서 수행하고 화면에 서버 필드명을 무작정 강제하지 않는다.

## 현재 어댑터

| backend | 화면 모델 |
| --- | --- |
| memberId | UserProfile.id 문자열 |
| nickname | UserProfile.name |
| profileImageUrl | UserProfile.avatarImageUri |
| backgroundImageUrl | UserProfile.backgroundImageUri |
| planCode | UserProfile.membershipTier 또는 플랜 id |
| tokens.accessToken | AuthSession.token 및 공통 Bearer 헤더 |
| plans 배열을 감싼 객체 | SubscriptionPlan[] |
| monthlyPrice·limits | 서버 값에 근거한 가격·한도 표시 문구 |

characterId·messageId·cursor의 숫자 문자열을 임의로 숫자 계산하거나 알려진 캐릭터 이름으로 치환하지 않는다. code는 로컬 시네마 자산 선택에만 사용하며 API 경로에는 id를 쓴다.
서버의 내부 프롬프트·API 키·빌링키를 화면 모델로 복사하지 않는다. 존재하지 않는 음성 URL·결제 결과·잔여량을 만들지 않는다.
오류는 ApiError의 status·code·message로 구분하며 성공 데이터처럼 반환하지 않는다.
