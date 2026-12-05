import { CreditCardOutlined, DashboardOutlined, NotificationOutlined, SmileOutlined, TeamOutlined } from '@ant-design/icons'
import type { ReactNode } from 'react'

// 옆 메뉴 목록. 화면을 추가할 때는 여기에 한 줄 넣고 App.tsx에서 그 경로의 페이지를 바꾼다
// 대화 조회는 메뉴가 아니라 회원 상세에서 들어간다 (S15P31C109-341)
export type MenuEntry = {
  path: string
  label: string
  icon: ReactNode
}

export const MENU: MenuEntry[] = [
  { path: '/dashboard', label: '대시보드', icon: <DashboardOutlined /> },
  { path: '/characters', label: '캐릭터', icon: <SmileOutlined /> },
  { path: '/members', label: '회원', icon: <TeamOutlined /> },
  { path: '/subscriptions', label: '구독·결제', icon: <CreditCardOutlined /> },
  { path: '/proactive-plans', label: '선제발화', icon: <NotificationOutlined /> },
]
