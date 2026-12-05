import { App as AntdApp, ConfigProvider, theme } from 'antd'
import type { MappingAlgorithm } from 'antd'
import koKR from 'antd/locale/ko_KR'
import type { ReactNode } from 'react'
import { createBrowserRouter, Navigate, RouterProvider } from 'react-router-dom'
import { AuthProvider } from './auth/AuthProvider'
import { RequireAdmin } from './auth/RequireAdmin'
import { AdminLayout } from './layout/AdminLayout'
import { MENU } from './layout/menu'
import { CharacterCreatePage } from './pages/CharacterCreatePage'
import { CharacterEditPage } from './pages/CharacterEditPage'
import { CharactersPage } from './pages/CharactersPage'
import { ConversationPage } from './pages/ConversationPage'
import { DashboardPage } from './pages/DashboardPage'
import { LoginPage } from './pages/LoginPage'
import { MemberDetailPage } from './pages/MemberDetailPage'
import { MembersPage } from './pages/MembersPage'
import { PreparingPage } from './pages/PreparingPage'
import { ProactivePlansPage } from './pages/ProactivePlansPage'
import { SubscriptionsPage } from './pages/SubscriptionsPage'

// 메뉴 경로별 화면. 여기 없는 메뉴는 "준비 중" 화면이 나온다
const MENU_PAGES: Record<string, ReactNode> = {
  '/dashboard': <DashboardPage />,
  '/characters': <CharactersPage />,
  '/members': <MembersPage />,
  '/subscriptions': <SubscriptionsPage />,
  '/proactive-plans': <ProactivePlansPage />,
}

// 주소 구조: /admin/login 과, 로그인한 관리자만 볼 수 있는 /admin/{메뉴}
// basename은 vite.config.ts의 base(/admin/)에서 가져온다. 경로를 바꿀 때는 그 한 곳만 고친다
const router = createBrowserRouter(
  [
    { path: '/login', element: <LoginPage /> },
    {
      element: <RequireAdmin />,
      children: [
        {
          element: <AdminLayout />,
          children: [
            { index: true, element: <Navigate to={MENU[0].path} replace /> },
            ...MENU.map((entry) => ({
              path: entry.path,
              element: MENU_PAGES[entry.path] ?? <PreparingPage title={entry.label} />,
            })),
            // 메뉴에 없는 하위 화면
            { path: '/characters/new', element: <CharacterCreatePage /> },
            { path: '/characters/:characterId', element: <CharacterEditPage /> },
            { path: '/members/:memberId', element: <MemberDetailPage /> },
            { path: '/conversations/:conversationId', element: <ConversationPage /> },
          ],
        },
      ],
    },
    { path: '*', element: <Navigate to="/" replace /> },
  ],
  { basename: import.meta.env.BASE_URL.replace(/\/$/, '') },
)

// 촘촘한 테마(compactAlgorithm)의 여백은 그대로 쓰고, 글자·부품 높이만 그 값보다 25% 키운다 (S15P31C109-363)
// 글자 12 → 15, 부품 높이 28 → 35. 줄 높이는 Ant Design 규칙(글자 크기 + 8)을 따른다
// 테마 설정의 token으로는 15가 안 나온다(계산식이 짝수로 맞춘다). 그래서 계산이 끝난 값을 여기서 덮어쓴다
const enlarge: MappingAlgorithm = (_seed, map) => ({
  ...map!,
  fontSize: 15,
  fontSizeSM: 13,
  fontSizeLG: 17,
  fontSizeXL: 20,
  fontSizeHeading4: 20,
  fontSizeHeading5: 17,
  lineHeight: 23 / 15,
  lineHeightSM: 21 / 13,
  lineHeightLG: 25 / 17,
  lineHeightHeading4: 28 / 20,
  lineHeightHeading5: 25 / 17,
  controlHeight: 35,
  controlHeightSM: 28,
  controlHeightLG: 42,
})

// compactAlgorithm: Ant Design 부품의 크기·여백을 한 단계 줄이는 테마. 한 화면에 더 많이 보이게 한다 (S15P31C109-363)
// AntdApp: 화면 위에 잠깐 뜨는 알림(message)을 쓰기 위한 Ant Design의 감싸는 부품
export default function App() {
  return (
    <ConfigProvider locale={koKR} theme={{ algorithm: [theme.compactAlgorithm, enlarge] }}>
      <AntdApp>
        <AuthProvider>
          <RouterProvider router={router} />
        </AuthProvider>
      </AntdApp>
    </ConfigProvider>
  )
}
