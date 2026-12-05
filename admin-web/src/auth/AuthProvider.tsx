import { useEffect, useMemo, useState } from 'react'
import type { ReactNode } from 'react'
import * as authApi from '../api/auth'
import { onSessionExpired } from '../api/client'
import { loadSession } from './session'
import type { AdminMember } from './session'
import { AuthContext } from './useAuth'
import type { AuthValue } from './useAuth'

// 로그인 상태를 화면 전체에 나눠 준다
// 새로고침해도 유지되도록 처음 값은 sessionStorage에서 읽는다
export function AuthProvider({ children }: { children: ReactNode }) {
  const [member, setMember] = useState<AdminMember | null>(() => loadSession()?.member ?? null)

  // API 호출 중 로그인이 풀리면(재발급 실패 등) 화면도 로그인 전 상태로 돌린다
  useEffect(() => {
    onSessionExpired(() => setMember(null))
    return () => onSessionExpired(() => {})
  }, [])

  const value = useMemo<AuthValue>(
    () => ({
      member,
      login: async (email, password) => {
        const session = await authApi.login(email, password)
        setMember(session.member)
      },
      logout: async () => {
        await authApi.logout()
        setMember(null)
      },
    }),
    [member],
  )

  return <AuthContext value={value}>{children}</AuthContext>
}
