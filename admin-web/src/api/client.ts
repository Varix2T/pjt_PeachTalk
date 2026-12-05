import { clearSession, loadSession, saveTokens } from '../auth/session'

// 메인 API 호출 공통 코드
// - 주소는 항상 같은 서버의 /api (로컬은 Vite 개발 서버가, 서버는 nginx가 메인 API로 넘긴다)
// - 오류 본문은 메인 API 공통 형식 { code, message }

const API_BASE = '/api'
const FALLBACK_MESSAGE = '요청을 처리하지 못했습니다.'

export class ApiError extends Error {
  readonly status: number
  readonly code: string

  constructor(status: number, code: string, message: string) {
    super(message)
    this.status = status
    this.code = code
  }
}

// 로그인이 풀렸을 때(재발급 실패 등) 화면 쪽에 알리는 연결 고리. AuthProvider가 등록한다
let sessionExpiredHandler: () => void = () => {}

export function onSessionExpired(handler: () => void): void {
  sessionExpiredHandler = handler
}

// 토큰을 직접 넘겨 한 번만 부른다 (로그인·재발급처럼 저장된 로그인 정보를 쓰지 않는 호출)
export async function request<T>(path: string, init: RequestInit = {}, accessToken?: string): Promise<T> {
  return parse<T>(await send(path, init, accessToken))
}

// 로그인한 관리자로 부른다. Access Token이 만료됐으면 재발급 뒤 한 번 다시 부른다
export async function api<T>(path: string, init: RequestInit = {}): Promise<T> {
  return parse<T>(await sendAsAdmin(path, init))
}

// 비공개 이미지(GET /api/images/{키})를 토큰을 붙여 파일 그대로 받는다 (S15P31C109-360)
// imageUrl은 서버가 준 주소(STORAGE_BASE_URL + 키). 서버 주소 부분은 버리고 같은 서버의 /api 경로로 부른다
//  - 서버: 원래 같은 주소라 그대로다
//  - 로컬: 메인 API 주소(예: localhost:8080)로 바로 부르면 다른 주소라 브라우저가 막으므로 개발 서버 /api를 거친다
// <img src>로는 Authorization 헤더를 붙일 수 없어서 이렇게 받아 blob 주소로 보여 준다
export async function apiImage(imageUrl: string): Promise<Blob> {
  const pathname = new URL(imageUrl, window.location.origin).pathname
  if (!pathname.startsWith(API_BASE + '/')) {
    throw new ApiError(0, 'INVALID_IMAGE_URL', '이미지 주소가 올바르지 않습니다.')
  }
  const response = await sendAsAdmin(pathname.slice(API_BASE.length), {})
  if (!response.ok) {
    throw await toApiError(response)
  }
  return response.blob()
}

async function sendAsAdmin(path: string, init: RequestInit): Promise<Response> {
  let response = await send(path, init, loadSession()?.accessToken)
  if (response.status === 401) {
    const error = await toApiError(response)
    const reissued = error.code === 'ACCESS_TOKEN_EXPIRED' && (await reissueOnce())
    if (!reissued) {
      expireSession()
      throw error
    }
    response = await send(path, init, loadSession()?.accessToken)
    if (response.status === 401) {
      expireSession()
    }
  }
  return response
}

function send(path: string, init: RequestInit, accessToken?: string): Promise<Response> {
  const headers = new Headers(init.headers)
  // 파일 업로드(FormData)는 브라우저가 경계값(boundary)을 넣은 multipart 형식을 직접 붙이므로 손대지 않는다
  if (init.body != null && !(init.body instanceof FormData) && !headers.has('Content-Type')) {
    headers.set('Content-Type', 'application/json')
  }
  if (accessToken) {
    headers.set('Authorization', `Bearer ${accessToken}`)
  }
  return fetch(API_BASE + path, { ...init, headers })
}

async function parse<T>(response: Response): Promise<T> {
  if (!response.ok) {
    throw await toApiError(response)
  }
  if (response.status === 204) {
    return undefined as T
  }
  return (await response.json()) as T
}

async function toApiError(response: Response): Promise<ApiError> {
  try {
    const body = (await response.json()) as { code?: string; message?: string }
    return new ApiError(response.status, body.code ?? 'UNKNOWN', body.message ?? FALLBACK_MESSAGE)
  } catch {
    // 본문이 JSON이 아닌 경우 (프록시 오류 페이지 등)
    return new ApiError(response.status, 'UNKNOWN', FALLBACK_MESSAGE)
  }
}

// 재발급은 한 번에 하나만 돈다
// 서버가 재발급 때 Refresh Token을 새것으로 바꾸므로(회전), 동시에 만료를 만난 요청들이
// 각자 재발급을 부르면 두 번째부터는 이미 버려진 토큰이라 실패하고 로그인이 풀린다
let reissuing: Promise<boolean> | null = null

function reissueOnce(): Promise<boolean> {
  reissuing ??= reissue().finally(() => {
    reissuing = null
  })
  return reissuing
}

async function reissue(): Promise<boolean> {
  const session = loadSession()
  if (!session) {
    return false
  }
  const response = await send('/auth/reissue', {
    method: 'POST',
    body: JSON.stringify({ refreshToken: session.refreshToken }),
  })
  if (!response.ok) {
    return false
  }
  const tokens = (await response.json()) as { accessToken: string; refreshToken: string }
  saveTokens({ accessToken: tokens.accessToken, refreshToken: tokens.refreshToken })
  return true
}

function expireSession(): void {
  clearSession()
  sessionExpiredHandler()
}
