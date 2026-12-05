import { Navigate, Outlet } from 'react-router-dom'
import { useAuth } from './useAuth'

// 로그인한 관리자만 아래 화면을 보여 준다. 아니면 로그인 화면으로 보낸다
export function RequireAdmin() {
  const { member } = useAuth()
  if (!member || member.role !== 'ADMIN') {
    return <Navigate to="/login" replace />
  }
  return <Outlet />
}
