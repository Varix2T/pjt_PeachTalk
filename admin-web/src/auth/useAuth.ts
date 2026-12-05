import { createContext, useContext } from 'react'
import type { AdminMember } from './session'

export type AuthValue = {
  // 로그인한 관리자. 로그인하지 않았으면 null
  member: AdminMember | null
  login: (email: string, password: string) => Promise<void>
  logout: () => Promise<void>
}

export const AuthContext = createContext<AuthValue | null>(null)

export function useAuth(): AuthValue {
  const value = useContext(AuthContext)
  if (!value) {
    throw new Error('useAuth는 AuthProvider 안에서만 쓸 수 있습니다.')
  }
  return value
}
