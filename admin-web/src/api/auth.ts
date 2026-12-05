import { clearSession, loadSession, saveSession } from '../auth/session'
import type { Session } from '../auth/session'
import { ApiError, api, request } from './client'

// 관리자 전용 로그인 API는 없다. 앱과 같은 /api/auth/login을 쓰고, 응답의 역할로 관리자인지 본다
// 화면에서 막는 것은 편의일 뿐이고, 실제 차단은 메인 API가 /api/admin/**에서 한다 (S15P31C109-329)

type LoginResponse = {
  member: { memberId: number; nickname: string; role: string }
  tokens: { accessToken: string; refreshToken: string }
}

export async function login(email: string, password: string): Promise<Session> {
  const { member, tokens } = await request<LoginResponse>('/auth/login', {
    method: 'POST',
    body: JSON.stringify({ email, password }),
  })

  if (member.role !== 'ADMIN') {
    // 일반 회원: 방금 발급된 Refresh Token이 서버에 남지 않게 바로 로그아웃시키고 거절한다
    await revoke(tokens.accessToken, tokens.refreshToken)
    throw new ApiError(403, 'ADMIN_REQUIRED', '관리자 계정이 아닙니다.')
  }

  const session: Session = {
    member: { memberId: member.memberId, nickname: member.nickname, role: member.role },
    accessToken: tokens.accessToken,
    refreshToken: tokens.refreshToken,
  }
  saveSession(session)
  return session
}

// 서버 응답과 상관없이 브라우저의 로그인 정보는 지운다
export async function logout(): Promise<void> {
  const session = loadSession()
  if (session) {
    try {
      await api<void>('/auth/logout', {
        method: 'POST',
        body: JSON.stringify({ refreshToken: session.refreshToken }),
      })
    } catch {
      // 이미 만료됐거나 서버에 닿지 않아도 화면에서는 로그아웃한다
    }
  }
  clearSession()
}

async function revoke(accessToken: string, refreshToken: string): Promise<void> {
  try {
    await request<void>('/auth/logout', { method: 'POST', body: JSON.stringify({ refreshToken }) }, accessToken)
  } catch {
    // 지우지 못해도 로그인은 거절한다. 남은 토큰은 만료되면 사라진다
  }
}
