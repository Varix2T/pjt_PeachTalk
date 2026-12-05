import { beforeEach, describe, expect, it, vi } from 'vitest'
import { loadSession, saveSession } from '../auth/session'
import { api, ApiError, apiImage, onSessionExpired } from './client'

// 테스트는 Node에서 돌아 sessionStorage·fetch가 없다. 가짜를 끼워 넣는다
function fakeStorage(): Storage {
  const data = new Map<string, string>()
  return {
    getItem: (key) => data.get(key) ?? null,
    setItem: (key, value) => void data.set(key, value),
    removeItem: (key) => void data.delete(key),
    clear: () => data.clear(),
    key: () => null,
    get length() {
      return data.size
    },
  }
}

function json(status: number, body: unknown): Response {
  return new Response(JSON.stringify(body), { status, headers: { 'Content-Type': 'application/json' } })
}

function authHeader(call: unknown[]): string | null {
  return new Headers((call[1] as RequestInit).headers).get('Authorization')
}

const expired = () => json(401, { code: 'ACCESS_TOKEN_EXPIRED', message: '토큰 만료' })
const fetchMock = vi.fn<typeof fetch>()

beforeEach(() => {
  vi.stubGlobal('sessionStorage', fakeStorage())
  vi.stubGlobal('fetch', fetchMock)
  fetchMock.mockReset()
  onSessionExpired(() => {})
  saveSession({
    member: { memberId: 1, nickname: '관리자', role: 'ADMIN' },
    accessToken: 'access-1',
    refreshToken: 'refresh-1',
  })
})

describe('api', () => {
  it('저장된 Access Token을 붙여 /api 아래로 부른다', async () => {
    fetchMock.mockResolvedValueOnce(json(200, { ok: true }))

    await expect(api('/admin/members')).resolves.toEqual({ ok: true })

    expect(fetchMock.mock.calls[0][0]).toBe('/api/admin/members')
    expect(authHeader(fetchMock.mock.calls[0])).toBe('Bearer access-1')
  })

  it('JSON 본문에는 Content-Type을 붙이고, 파일(FormData)에는 붙이지 않는다', async () => {
    fetchMock.mockImplementation(async () => json(200, { ok: true })) // 응답 본문은 한 번만 읽히므로 부를 때마다 새로 만든다

    await api('/admin/characters/1', { method: 'PATCH', body: JSON.stringify({ name: '루미' }) })
    const form = new FormData()
    form.append('type', 'GALLERY')
    await api('/admin/characters/1/images', { method: 'POST', body: form })

    const contentType = (call: unknown[]) => new Headers((call[1] as RequestInit).headers).get('Content-Type')
    expect(contentType(fetchMock.mock.calls[0])).toBe('application/json')
    // 브라우저가 boundary를 넣은 multipart/form-data를 직접 붙인다
    expect(contentType(fetchMock.mock.calls[1])).toBeNull()
    expect(authHeader(fetchMock.mock.calls[1])).toBe('Bearer access-1')
  })

  it('Access Token이 만료되면 재발급한 뒤 새 토큰으로 다시 부른다', async () => {
    fetchMock
      .mockResolvedValueOnce(expired())
      .mockResolvedValueOnce(json(200, { accessToken: 'access-2', refreshToken: 'refresh-2' }))
      .mockResolvedValueOnce(json(200, { ok: true }))

    await expect(api('/admin/members')).resolves.toEqual({ ok: true })

    expect(fetchMock.mock.calls[1][0]).toBe('/api/auth/reissue')
    expect((fetchMock.mock.calls[1][1] as RequestInit).body).toBe(JSON.stringify({ refreshToken: 'refresh-1' }))
    expect(authHeader(fetchMock.mock.calls[2])).toBe('Bearer access-2')
    // Refresh Token도 새것으로 바뀐다 (회전)
    expect(loadSession()?.refreshToken).toBe('refresh-2')
  })

  it('동시에 만료를 만난 요청들은 재발급을 한 번만 부른다', async () => {
    fetchMock.mockImplementation(async (input, init) => {
      if (input === '/api/auth/reissue') {
        return json(200, { accessToken: 'access-2', refreshToken: 'refresh-2' })
      }
      const token = new Headers(init?.headers).get('Authorization')
      return token === 'Bearer access-2' ? json(200, { ok: true }) : expired()
    })

    await Promise.all([api('/admin/members'), api('/admin/characters'), api('/admin/payments')])

    const reissueCalls = fetchMock.mock.calls.filter((call) => call[0] === '/api/auth/reissue')
    expect(reissueCalls).toHaveLength(1)
  })

  it('재발급에 실패하면 로그인 정보를 지우고 화면에 알린다', async () => {
    const handler = vi.fn()
    onSessionExpired(handler)
    fetchMock
      .mockResolvedValueOnce(expired())
      .mockResolvedValueOnce(json(401, { code: 'REFRESH_TOKEN_INVALID', message: '다시 로그인해 주세요.' }))

    await expect(api('/admin/members')).rejects.toBeInstanceOf(ApiError)

    expect(loadSession()).toBeNull()
    expect(handler).toHaveBeenCalledOnce()
  })

  it('만료가 아닌 401이면 재발급하지 않고 로그인을 푼다', async () => {
    const handler = vi.fn()
    onSessionExpired(handler)
    fetchMock.mockResolvedValueOnce(json(401, { code: 'UNAUTHORIZED', message: '로그인이 필요합니다.' }))

    await expect(api('/admin/members')).rejects.toMatchObject({ status: 401, code: 'UNAUTHORIZED' })

    expect(fetchMock).toHaveBeenCalledOnce()
    expect(loadSession()).toBeNull()
    expect(handler).toHaveBeenCalledOnce()
  })

  it('그 밖의 오류는 서버의 code·message를 담아 던지고 로그인은 유지한다', async () => {
    fetchMock.mockResolvedValueOnce(json(403, { code: 'ADMIN_REQUIRED', message: '관리자만 사용할 수 있습니다.' }))

    await expect(api('/admin/members')).rejects.toMatchObject({
      status: 403,
      code: 'ADMIN_REQUIRED',
      message: '관리자만 사용할 수 있습니다.',
    })
    expect(loadSession()).not.toBeNull()
  })
})

describe('apiImage', () => {
  beforeEach(() => {
    vi.stubGlobal('window', { location: { origin: 'http://localhost:5173' } })
  })

  it('서버가 준 이미지 주소의 서버 부분을 버리고 같은 서버 /api 경로로 토큰을 붙여 부른다', async () => {
    fetchMock.mockResolvedValueOnce(new Response(new Uint8Array([1, 2, 3]), { status: 200 }))

    const blob = await apiImage('http://localhost:8080/api/images/characters/3/gallery/abc.png')

    expect(fetchMock.mock.calls[0][0]).toBe('/api/images/characters/3/gallery/abc.png')
    expect(authHeader(fetchMock.mock.calls[0])).toBe('Bearer access-1')
    expect(blob.size).toBe(3)
  })

  it('없는 이미지면 서버의 code·message를 담아 던진다', async () => {
    fetchMock.mockResolvedValueOnce(json(404, { code: 'NOT_FOUND', message: '요청한 대상을 찾을 수 없습니다.' }))

    await expect(apiImage('/api/images/characters/3/gallery/gone.png')).rejects.toMatchObject({
      status: 404,
      code: 'NOT_FOUND',
    })
  })

  it('/api 밖의 주소는 부르지 않는다', async () => {
    await expect(apiImage('https://example.com/other/a.png')).rejects.toMatchObject({ code: 'INVALID_IMAGE_URL' })
    expect(fetchMock).not.toHaveBeenCalled()
  })
})
