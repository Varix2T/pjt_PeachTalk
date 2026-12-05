/**
 * 피치톡 API 환경 설정
 *
 * [시스템 구조도 원칙]
 * React Native 앱 -> HTTPS -> nginx 리버스 프록시 -> Spring Boot API (/api)
 * FastAPI(LLM/TTS) 및 결제 검증은 Spring Boot가 내부에서 통신하므로,
 * 앱 클라이언트는 오직 Spring Boot REST API 엔드포인트만 호출합니다.
 */

export interface ApiConfig {
  baseUrl: string;
  timeoutMs: number;
  authToken: string | null;
}

export const API_CONFIG: ApiConfig = {
  baseUrl: (process.env.EXPO_PUBLIC_API_BASE_URL || '').trim().replace(/\/+$/, ''),
  timeoutMs: 15000,
  authToken: null,
};

// Access Token이 바뀌면(로그인·재발급·로그아웃) 알린다. 이미지처럼 API 클라이언트를 거치지 않고
// 토큰을 직접 붙이는 곳이 새 토큰으로 다시 그리기 위해 쓴다 (S15P31C109-319)
const accessTokenListeners = new Set<() => void>();

export const setAuthToken = (token: string | null) => {
  if (API_CONFIG.authToken === token) return;
  API_CONFIG.authToken = token;
  accessTokenListeners.forEach((listener) => listener());
};
export const getAccessToken = () => API_CONFIG.authToken;
export const subscribeAccessToken = (listener: () => void) => {
  accessTokenListeners.add(listener);
  return () => { accessTokenListeners.delete(listener); };
};

export interface SessionTokens {
  accessToken: string;
  refreshToken: string;
}

let refreshToken: string | null = null;
let sessionVersion = 0;
const sessionListeners = new Set<() => void>();

// Access Token은 메모리에만 둔다. 자동 로그인용 Refresh Token은 기기 저장소에도 남긴다.
// 저장 방법은 tokenStorage가 등록한다 (이 파일은 기기 API에 의존하지 않는다).
let persistRefreshToken: (token: string | null) => void = () => {};
export const setRefreshTokenPersister = (persist: (token: string | null) => void) => {
  persistRefreshToken = persist;
};

// persist=false는 기기에 저장된 토큰은 두고 메모리 세션만 바꿀 때 쓴다 (자동 로그인 중 일시적 실패).
export const setSessionTokens = (tokens: SessionTokens | null, { persist = true } = {}) => {
  sessionVersion++;
  setAuthToken(tokens?.accessToken ?? null);
  refreshToken = tokens?.refreshToken ?? null;
  if (persist) persistRefreshToken(refreshToken);
  sessionListeners.forEach((listener) => listener());
};
export const getRefreshToken = () => refreshToken;
export const getSessionVersion = () => sessionVersion;
export const replaceRefreshedTokens = (tokens: SessionTokens, expected: string) => {
  if (refreshToken !== expected) return false;
  setAuthToken(tokens.accessToken);
  refreshToken = tokens.refreshToken;
  // Refresh Token은 회전된다. 기기 값도 바꾸지 않으면 다음 실행 때 이미 쓴 토큰을 보내 401이 난다.
  persistRefreshToken(refreshToken);
  return true;
};
export const subscribeSession = (listener: () => void) => {
  sessionListeners.add(listener);
  return () => { sessionListeners.delete(listener); };
};

// 토스 카드 등록창(자동결제)용 클라이언트 키. "API 개별 연동 키"(test_ck_/live_ck_)만 쓴다.
// 결제위젯 키(test_gck_)로는 카드 등록창이 열리지 않는다. 백엔드 시크릿 키와 같은 상점(MID)의 키여야 한다.
export const TOSS_CLIENT_KEY = (process.env.EXPO_PUBLIC_TOSS_CLIENT_KEY || '').trim();

export const REGISTRATION_TERMS = [
  { termsType: 'TERMS_OF_SERVICE' as const, label: '이용약관',
    url: process.env.EXPO_PUBLIC_TERMS_URL || '', version: process.env.EXPO_PUBLIC_TERMS_VERSION || '' },
  { termsType: 'PRIVACY_POLICY' as const, label: '개인정보처리방침',
    url: process.env.EXPO_PUBLIC_PRIVACY_URL || '', version: process.env.EXPO_PUBLIC_PRIVACY_VERSION || '' },
];

export const getHeaders = (): Record<string, string> => {
  const headers: Record<string, string> = {
    'Content-Type': 'application/json',
    'Accept': 'application/json',
  };
  if (API_CONFIG.authToken) {
    headers['Authorization'] = `Bearer ${API_CONFIG.authToken}`;
  }
  return headers;
};
