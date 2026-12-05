// 로그인 정보 보관소. sessionStorage에 두므로 탭을 닫으면 로그아웃된다
// (localStorage는 브라우저를 꺼도 남는다. 관리자 화면이라 남기지 않는 쪽을 골랐다)

export type AdminMember = {
  memberId: number
  nickname: string
  role: string
}

export type Tokens = {
  accessToken: string
  refreshToken: string
}

export type Session = Tokens & { member: AdminMember }

const STORAGE_KEY = 'peachtalk.admin.session'

export function loadSession(): Session | null {
  const raw = sessionStorage.getItem(STORAGE_KEY)
  if (!raw) {
    return null
  }
  try {
    return JSON.parse(raw) as Session
  } catch {
    // 값이 깨졌으면 로그인하지 않은 것으로 본다
    sessionStorage.removeItem(STORAGE_KEY)
    return null
  }
}

export function saveSession(session: Session): void {
  sessionStorage.setItem(STORAGE_KEY, JSON.stringify(session))
}

// 토큰 재발급 뒤 토큰만 바꾼다. 서버가 Refresh Token도 새로 주므로(회전) 둘 다 바꿔야 한다
export function saveTokens(tokens: Tokens): void {
  const session = loadSession()
  if (session) {
    saveSession({ ...session, ...tokens })
  }
}

export function clearSession(): void {
  sessionStorage.removeItem(STORAGE_KEY)
}
