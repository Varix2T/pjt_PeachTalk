import {
  API_CONFIG, getHeaders, getRefreshToken, getSessionVersion, replaceRefreshedTokens,
  setSessionTokens, type SessionTokens,
} from './apiConfig';

export class ApiError extends Error {
  constructor(public readonly code: string, message: string, public readonly status?: number) {
    super(message);
    this.name = 'ApiError';
  }
}

export const unsupported = (message: string): never => {
  throw new ApiError('FEATURE_UNAVAILABLE', message);
};

export function parseTokens(value: unknown): SessionTokens {
  const data = value as Partial<SessionTokens> | null;
  if (!data || typeof data.accessToken !== 'string' || !data.accessToken.trim()
    || typeof data.refreshToken !== 'string' || !data.refreshToken.trim()) {
    throw new ApiError('INVALID_RESPONSE', '로그인 응답을 확인하지 못했습니다.');
  }
  return { accessToken: data.accessToken, refreshToken: data.refreshToken };
}

interface RequestOptions {
  method?: 'GET' | 'POST' | 'PATCH' | 'DELETE';
  json?: unknown;
  body?: FormData;
  auth?: boolean;
  timeoutMs?: number;
  signal?: AbortSignal;
}

// API 경로(/chats/...)를 서버 전체 주소로 바꾼다. fetch를 거치지 않는 재생기·이미지가 같은 주소 검사를 쓰도록 내보낸다
export function requestUrl(path: string) {
  let base: URL;
  try { base = new URL(API_CONFIG.baseUrl); }
  catch { throw new ApiError('API_NOT_CONFIGURED', '서버 연결 주소가 설정되지 않았습니다.'); }
  if (!['https:', 'http:'].includes(base.protocol) || base.username || base.password || base.search || base.hash
    || base.hostname === 'api.example.com'
    || !path.startsWith('/') || path.startsWith('//') || /[?#]/.test(base.pathname)) {
    throw new ApiError('API_NOT_CONFIGURED', '서버 연결 주소를 확인해주세요.');
  }
  return API_CONFIG.baseUrl.replace(/\/+$/, '') + path;
}

async function send<T>(path: string, options: RequestOptions): Promise<T> {
  const url = requestUrl(path);
  const controller = new AbortController();
  const abort = () => controller.abort();
  if (options.signal?.aborted) abort();
  options.signal?.addEventListener('abort', abort, { once: true });
  const timer = setTimeout(abort, options.timeoutMs ?? API_CONFIG.timeoutMs);
  const headers = getHeaders();
  if (options.auth === false) delete headers.Authorization;
  if (options.body || options.json === undefined) delete headers['Content-Type'];
  try {
    const response = await fetch(url, {
      method: options.method || 'GET', headers, signal: controller.signal,
      body: options.body ?? (options.json === undefined ? undefined : JSON.stringify(typeof options.json === 'function' ? options.json() : options.json)),
    });
    const text = await response.text();
    let data: unknown;
    try { data = text ? JSON.parse(text) : undefined; }
    catch {
      if (response.ok) throw new ApiError('INVALID_RESPONSE', '서버 응답을 확인하지 못했습니다.', response.status);
    }
    if (!response.ok) {
      const error = data as { code?: unknown; message?: unknown } | undefined;
      throw new ApiError(
        typeof error?.code === 'string' ? error.code : `HTTP_${response.status}`,
        typeof error?.message === 'string' ? error.message : '요청을 처리하지 못했습니다.', response.status,
      );
    }
    if (response.status !== 204 && data === undefined) {
      throw new ApiError('INVALID_RESPONSE', '서버 응답이 비어 있습니다.', response.status);
    }
    return data as T;
  } catch (error) {
    if (error instanceof ApiError) throw error;
    if (controller.signal.aborted) {
      throw new ApiError(options.signal?.aborted ? 'REQUEST_CANCELLED' : 'REQUEST_TIMEOUT',
        options.signal?.aborted ? '요청이 취소되었습니다.' : '응답 시간이 초과되었습니다. 다시 시도해주세요.');
    }
    throw new ApiError('NETWORK_ERROR', '서버에 연결하지 못했습니다. 연결 상태를 확인해주세요.');
  } finally {
    clearTimeout(timer);
    options.signal?.removeEventListener('abort', abort);
  }
}

let refreshing: { token: string; promise: Promise<void> } | null = null;

function refreshSession(): Promise<void> {
  const token = getRefreshToken();
  if (!token) {
    setSessionTokens(null);
    return Promise.reject(new ApiError('UNAUTHORIZED', '다시 로그인해주세요.', 401));
  }
  if (refreshing?.token === token) return refreshing.promise;
  const promise = (async () => {
    try {
      const tokens = parseTokens(await send('/auth/reissue', { method: 'POST', auth: false, json: { refreshToken: token } }));
      if (!replaceRefreshedTokens(tokens, token)) throw new ApiError('SESSION_CHANGED', '로그인 상태가 변경되었습니다.');
    } catch (error) {
      if (getRefreshToken() === token && error instanceof ApiError
        && (error.status === 401 || error.code === 'INVALID_RESPONSE')) setSessionTokens(null);
      throw error;
    }
  })();
  refreshing = { token, promise };
  void promise.finally(() => { if (refreshing?.promise === promise) refreshing = null; }).catch(() => {});
  return promise;
}

export async function apiRequest<T>(path: string, options: RequestOptions = {}): Promise<T> {
  const version = getSessionVersion();
  const access = API_CONFIG.authToken;
  try {
    const result = await send<T>(path, options);
    if (options.auth !== false && getSessionVersion() !== version) throw new ApiError('SESSION_CHANGED', '로그인 상태가 변경되었습니다.');
    return result;
  }
  catch (error) {
    if (!(error instanceof ApiError) || error.status !== 401 || options.auth === false) throw error;
    if (getSessionVersion() !== version) throw new ApiError('SESSION_CHANGED', '로그인 상태가 변경되었습니다.');
    if (error.code !== 'ACCESS_TOKEN_EXPIRED') {
      if (API_CONFIG.authToken === access) setSessionTokens(null);
      throw error;
    }
    if (API_CONFIG.authToken === access) await refreshSession();
    if (getSessionVersion() !== version) throw new ApiError('SESSION_CHANGED', '로그인 상태가 변경되었습니다.');
    // 인증 실패에만 1회 재요청. 생성 오류·타임아웃·서버 오류에는 재요청하지 않는다.
    try {
      const result = await send<T>(path, options);
      if (getSessionVersion() !== version) throw new ApiError('SESSION_CHANGED', '로그인 상태가 변경되었습니다.');
      return result;
    }
    catch (retryError) {
      if (retryError instanceof ApiError && retryError.status === 401 && getSessionVersion() === version) setSessionTokens(null);
      throw retryError;
    }
  }
}
