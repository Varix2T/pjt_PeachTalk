# 피치톡 목업 기본 스타일 규칙

작성 기준: 2026-10-20. React Native + TypeScript + Expo 모바일 앱에 적용한다.

**기본 배경은 `#FFF8FA`, 주요 버튼은 `#F45B98`, 본문은 `#102440`으로 통일한다.**
스타일은 `StyleSheet.create()`로 작성하고 색상·간격·글자는 공통 테마를 가져온다. 아래 값은 현재 코드 기준이며, 화면 전용 예외는 4절에 정리했다.

원본: [colors.ts](../src/theme/colors.ts) · [spacing.ts](../src/theme/spacing.ts) · [typography.ts](../src/theme/typography.ts)

## 1. 공통 색상

| 용도 | 색상 코드 | 사용할 토큰 |
| --- | --- | --- |
| 일반 화면·기본 헤더 배경 | `#FFF8FA` | `colors.background` |
| 설정 계열 화면·보조 영역 배경 | `#FFF0F5` | `colors.backgroundSecondary` |
| 더 진한 보조 배경 | `#F9E3ED` | `colors.backgroundTertiary` |
| 카드·설정 목록 행 배경 | `#FFFFFF` | `colors.card` |
| 팝업 배경 | `#FFFAFC` | `colors.cardSubtle` |
| 주요 버튼·선택 상태·배지 | `#F45B98` | `colors.peachPrimary` |
| 선택·강조 영역의 연한 배경 | `#FFEAF2` | `colors.peachLight` |
| 핑크 테두리 | `#FAC5DC` | `colors.peachBorder` |
| 제목·본문·기본 아이콘 | `#102440` | `colors.textPrimary` |
| 부가 설명·보조 아이콘 | `#7F7E9E` | `colors.textSecondary` |
| 입력 안내·약한 설명 | `#9290AD` | `colors.textMuted` |
| 비활성 텍스트용 | `#CDC2CF` | `colors.textDisabled` |
| 기본 테두리·구분선 | `#F3DEEA` | `colors.borderLight` |
| 더 뚜렷한 테두리 | `#EBCDDD` | `colors.borderMedium` |
| 강조 테두리 | `#CFB9CC` | `colors.borderDark` |
| 버튼 위 흰 글자·아이콘 | `#FFFFFF` | `colors.white` |
| 사용자 기본 아바타 | `#F7D1E3` | `colors.avatarPlaceholder` |
| 성공 | `#10B981` | `colors.success` |
| 주의 | `#F59E0B` | `colors.warning` |
| 오류·삭제 등 위험 동작 | `#EF4444` | `colors.error` |
| 오류 안내 배경 | `#FEE2E2` | `colors.errorLight` |
| 정보 안내 | `#3B82F6` | `colors.info` |

같은 용도에 비슷한 HEX 값을 새로 추가하지 않는다. 공통 색상을 바꿀 때는 `colors.ts`를 수정한다. 오류 빨강과 브랜드 핑크는 각각 오류·선택 의미에 맞춰 사용한다.

## 2. 버튼

[PrimaryButton](../src/components/common/PrimaryButton.tsx)을 우선 재사용한다.

| variant | 배경 | 글자 | 테두리 |
| --- | --- | --- | --- |
| `primary`: 저장·확인·시작 | `#F45B98` | `#FFFFFF` | 없음 |
| `outline`: 테두리형 보조 동작 | `#FFF8FA` | `#F45B98` | `#FAC5DC`, 두께 `1` |
| `secondary`: 취소·보조 동작 | `#FFF0F5` | `#102440` | 없음 |
| `danger`: 삭제·초기화 등 | `#EF4444` | `#FFFFFF` | 없음 |

- 공통 모서리는 `14`, 글자는 `fontSize.base` = `15` / `fontWeight.bold` = `'700'`이다.
- 기본 `md` 패딩은 세로 `12` / 가로 `20`. `sm`은 `8` / `12`, `lg`는 `15` / `24`다. 높이는 패딩과 콘텐츠로 결정한다.
- 비활성은 `opacity: 0.45`와 `disabled`를 함께 적용한다. 로딩 중에도 중복 클릭을 막는다.
- 현재 눌림 표현은 `activeOpacity: 0.8`이다. `colors.peachHover`는 등록된 토큰이며 현재 버튼의 자동 눌림 색상이 아니다.

## 3. 간격·글자·기본 컴포넌트

React Native 숫자 길이는 화면 밀도에 독립적인 단위다. `16px` 대신 `16`을 사용한다.

| 항목 | 기준 |
| --- | --- |
| 간격 토큰 | `xxs: 2`, `xs: 4`, `sm: 8`, `md: 12`, `lg: 16`, `xl: 20`, `xxl: 24`, `xxxl: 32`, `huge: 40` |
| 기본 화면 좌우 여백 | `spacing.lg` = `16`. 로그인·가입 폼은 현재 `spacing.xxl` = `24` |
| 카드 안쪽 여백 | `spacing.lg` = `16`. `SectionCard`는 `contentPadding`으로 적용 |
| 카드 모서리·테두리 | `borderRadius.lg` = `16`, `borderWidth: 1`, `colors.borderLight` |
| 모서리 토큰 | `xs: 4`, `sm: 8`, `md: 12`, `lg: 16`, `xl: 20`, `xxl: 24`, `pill/circle: 9999` |
| 글자 크기 토큰 | `caption: 11`, `xs: 12`, `sm: 13`, `body: 14`, `base: 15`, `subtitle: 16`, `title: 18`, `heading: 20`, `largeHeading: 24`, `hero: 28` |
| 제목·본문·설명 | 화면 제목 `20` / `'700'`, 일반 본문 `14~15` / `'400'`, 보조 설명 `11~13` / `'400'` |
| 캐릭터·채팅 목록 글자 | 사용자·캐릭터·대화방 이름 `18`, 상태 메시지·소개·최근 대화 `13`, 영문 이름·개수·시각 등 보조 정보 `12`. 캐릭터 목록의 섹션 제목은 `18`, 상단 헤더 제목은 `20` |
| 글자 굵기 | `regular: '400'`, `medium: '500'`, `semibold: '600'`, `bold: '700'` |
| 줄 높이 토큰 | `compact: 16`, `normal: 20`, `relaxed: 24`, `loose: 28`. 실제 글자 크기에 맞춰 선택 |
| 기본 헤더 | [AppHeader](../src/components/common/AppHeader.tsx), 최소 높이 `64`, 좌우 패딩 `16`, 하단 `hairlineWidth` 구분선 |
| 로그인·가입 입력창 | 배경 `#FFF0F5`, 테두리 `#F3DEEA` / `1`, 모서리 `14`, 높이 `50`, 글자 `15` |
| 하단 탭 | [BottomTabBar](../src/navigation/BottomTabBar.tsx), 배경 `#FFF8FA`, 선택 `#F45B98`, 비선택 `#9592B0`, 높이 `68` |

앱의 안전 영역 여백은 별도로 반영한다. 헤더·탭 높이에 상태 표시줄이나 하단 시스템 영역 높이를 임의로 더하지 않는다. 신규 작은 버튼은 `hitSlop` 등을 활용해 터치 영역 `44 × 44` 이상을 확보하도록 한다.

## 4. 화면 전용 예외

| 화면·요소 | 현재 적용 값과 유지할 규칙 |
| --- | --- |
| 프로필 하단 채널 버튼 | 배경 `colors.charcoalCard` = `#3F414C`, 흰 글자. 대화 버튼은 기본 핑크. 두 버튼 모두 최소 높이 `62`, 모서리 `18` |
| 프로필 캐릭터 이름 | 글자 크기 `32`. 일반 화면 제목 크기에 일괄 맞추지 않음 |
| 일반 대화 배경 | 기본 `colors.chatBackground` = `#FCE6EF`. 사용자가 고른 방 배경색·사진이 있으면 우선 적용 |
| AI 말풍선 | 배경 `colors.bubbleAiBg` = `rgba(255, 253, 254, 0.96)`, 글자 `colors.bubbleAiText` = `#102440`, 흰 테두리 `1` |
| 사용자 말풍선 | 배경 `colors.bubbleUserBg` = `#FFDCEB`, 글자 `colors.bubbleUserText` = `#102440`, 테두리 `colors.bubbleUserBorder` = `#FFF7FB` / `1` |
| 말풍선 모양·글자 | 모서리 `24`, AI 왼쪽 위만 `6`. 가로 패딩 `12`, 세로 `14`, 글자 `15`, 줄 높이 `24` |
| 검색 결과 강조 | 배경 `#FFEAF2`, 테두리 `#F45B98` / `2`. 전송 실패 테두리는 오류 빨강 |
| 채팅 입력 캡슐 | 배경 `colors.surfaceGlass` = `rgba(255, 250, 252, 0.92)`, 흰 테두리 `1`, 모서리 `30`, 최소 높이 `58` |
| 전송 버튼 | 원형 `42 × 42`. 활성 배경 `#F45B98`, 비활성 배경 `#FAC5DC`, 아이콘 흰색 |
| 시네마 대사 카드 | `colors.surfaceGlass`, 흰 테두리 `1.5`, 모서리 `26`, 대사 글자 `18` / 줄 높이 `29` |
| 채팅방 더보기 팝업 | 배경 `#FFFAFC`, 테두리 `#F3DEEA` / `1`, 모서리 `16`. 오른쪽 상단에 배치 |
| 그림자 | 일반 `SectionCard`에는 없음. 팝업은 네이비 그림자, `shadowOpacity: 0.14`, `shadowRadius: 16`, `shadowOffset: { width: 0, height: 6 }`, Android `elevation: 9` |

캐릭터별 색상은 서버의 `character.themeColor`에서 읽는다. 공식 색상 계열은 아야 라벤더·코미 핑크·니아 민트이며, 정확한 HEX 확정 전 목업은 `colors.textSecondary`를 임시색으로 사용한다. 이전 캐릭터별 테마 토큰과 `avatarBg`는 사용하지 않는다. 캐릭터 색상을 앱 공통 버튼 색상으로 확장하지 않는다.

현재 캐릭터 대표·미니 사진은 `characterImages`, `characterMiniImages`의 로컬 자산을 사용한다. 임시 매핑·선택 코드·목업은 `API 연결 시 삭제 필요` 시작·끝 주석으로 표시한다. 서버 이미지 URL의 타입·수신·검증·표시 코드는 주석으로 보관한다. API 연결 시 `profileImageUrl`, `miniImageUrl` 사용 코드를 복원하고 임시 부분을 제거한다. 로컬 이미지가 없거나 로딩에 실패하면 공통 배경과 이름 첫 글자를 표시한다.

## 5. 적용 예시

`src/screens/<영역>/`에 있는 화면에서 사용하는 예시다.

```tsx
import { StyleSheet } from 'react-native';
import { colors } from '../../theme/colors';
import { spacing, borderRadius } from '../../theme/spacing';
import { fontSize, fontWeight } from '../../theme/typography';

const styles = StyleSheet.create({
  screen: { flex: 1, backgroundColor: colors.background },
  content: { padding: spacing.lg, gap: spacing.md },
  title: {
    color: colors.textPrimary,
    fontSize: fontSize.heading,
    fontWeight: fontWeight.bold,
  },
  card: {
    backgroundColor: colors.card,
    borderRadius: borderRadius.lg,
    borderWidth: 1,
    borderColor: colors.borderLight,
    padding: spacing.lg,
  },
});
```

새 화면은 위 기본값과 공통 컴포넌트부터 적용한다. 특수 화면의 색상·크기가 필요하면 용도와 예외를 이 문서에 함께 기록한다. 이번 문서는 기준 정리이며 기존 화면 코드를 일괄 변경하지 않는다.
