/**
 * 토스 카드 등록창(자동결제 빌링 인증) 로직 (S15P31C109-289)
 *
 * 토스 RN SDK는 카드 등록을 지원하지 않아서 WebView 안에서 토스 JS SDK v2의 requestBillingAuth를 연다.
 * 등록이 끝나면 토스가 successUrl·failUrl로 이동시키는데, 이 주소는 실제로 열지 않고 WebView가 가로채서
 * 아래 parseBillingRedirect로 결과(authKey 또는 실패 코드)를 꺼낸다.
 *
 * 이 파일은 화면·기기 API에 의존하지 않는다 (단위 테스트 대상).
 */

// WebView에 넣는 HTML의 출처. success·fail 주소도 이 출처 아래에 두고, 실제 요청은 보내지 않는다.
export const BILLING_PAGE_ORIGIN = 'https://localhost';
export const BILLING_SUCCESS_URL = BILLING_PAGE_ORIGIN + '/billing/success';
export const BILLING_FAIL_URL = BILLING_PAGE_ORIGIN + '/billing/fail';
export const TOSS_SDK_URL = 'https://js.tosspayments.com/v2/standard';

// 사용자가 등록창을 닫거나 취소했을 때 토스가 주는 코드. 오류 안내 없이 조용히 닫는다
export const BILLING_CANCEL_CODES = ['PAY_PROCESS_CANCELED', 'USER_CANCEL'];
// 등록창 HTML이 SDK를 못 불렀거나 SDK 호출이 바로 실패했을 때 WebView로 보내는 코드
export const BILLING_SDK_ERROR = 'TOSS_SDK_ERROR';

export type BillingResult =
  | { type: 'success'; authKey: string; customerKey: string }
  | { type: 'cancel' }
  | { type: 'fail'; code: string; message: string };

// WebView가 이동하려는 주소를 어떻게 다룰지
// - result: success·fail 주소. 이동을 막고 결과를 처리한다
// - load:   토스 등록창 페이지(https). WebView 안에서 연다
// - external: 카드사·간편결제 앱 주소(intent://, 앱 스킴). 기기 앱으로 넘긴다
// - block:  그 밖의 주소(http 등). 열지 않는다
export type BillingNavigation =
  | { action: 'result'; result: BillingResult }
  | { action: 'load' }
  | { action: 'external'; url: string }
  | { action: 'block' };

const DEFAULT_FAIL_MESSAGE = '카드를 등록하지 못했어요. 다시 시도해 주세요.';

// SDK에 넘기는 값을 <script> 안에 안전하게 넣는다 (</script> 등으로 스크립트가 끊기지 않게)
const scriptValue = (value: string) => JSON.stringify(value).replace(/</g, '\\u003c').replace(/>/g, '\\u003e')
  .replace(/\u2028/g, '\\u2028').replace(/\u2029/g, '\\u2029');

export function buildBillingAuthHtml(clientKey: string, customerKey: string): string {
  if (!clientKey.trim()) throw new Error('토스 클라이언트 키가 설정되지 않았습니다.');
  if (!customerKey.trim()) throw new Error('결제 고객 정보가 없습니다.');
  return `<!doctype html>
<html lang="ko">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<style>html,body{margin:0;height:100%;background:#fff;font-family:sans-serif}
p{margin:0;padding:24px;text-align:center;color:#666;font-size:14px}</style>
</head>
<body>
<p>카드 등록창을 여는 중이에요…</p>
<script>
function report(code, message) {
  if (window.ReactNativeWebView) {
    window.ReactNativeWebView.postMessage(JSON.stringify({ code: code, message: message || '' }));
  }
}
function openBillingAuth() {
  try {
    var payment = TossPayments(${scriptValue(clientKey)}).payment({ customerKey: ${scriptValue(customerKey)} });
    Promise.resolve(payment.requestBillingAuth({
      method: 'CARD',
      successUrl: ${scriptValue(BILLING_SUCCESS_URL)},
      failUrl: ${scriptValue(BILLING_FAIL_URL)}
    })).catch(function (error) {
      report((error && error.code) || ${scriptValue(BILLING_SDK_ERROR)}, error && error.message);
    });
  } catch (error) {
    report((error && error.code) || ${scriptValue(BILLING_SDK_ERROR)}, error && error.message);
  }
}
</script>
<script src=${scriptValue(TOSS_SDK_URL)} onload="openBillingAuth()" onerror="report('${BILLING_SDK_ERROR}', '')"></script>
</body>
</html>`;
}

// 주소의 쿼리 문자열을 읽는다. RN의 URL 구현은 searchParams가 불완전해서 직접 나눈다
function queryOf(url: string): Record<string, string> {
  const query = url.split('#')[0].split('?')[1] ?? '';
  const result: Record<string, string> = {};
  for (const pair of query.split('&')) {
    if (!pair) continue;
    const [rawKey, ...rest] = pair.split('=');
    try {
      const key = decodeURIComponent(rawKey.replace(/\+/g, ' '));
      if (!(key in result)) result[key] = decodeURIComponent(rest.join('=').replace(/\+/g, ' '));
    } catch {
      // 깨진 인코딩은 무시한다 (값이 없으면 실패로 처리된다)
    }
  }
  return result;
}

const pathOf = (url: string) => url.split('#')[0].split('?')[0];

// 토스 SDK가 WebView로 보낸 오류(postMessage)를 결과로 바꾼다
export function billingResultFromError(code: unknown, message: unknown): BillingResult {
  const errorCode = typeof code === 'string' && code ? code : BILLING_SDK_ERROR;
  if (BILLING_CANCEL_CODES.includes(errorCode)) return { type: 'cancel' };
  if (errorCode === BILLING_SDK_ERROR) {
    return { type: 'fail', code: errorCode, message: '카드 등록창을 열지 못했어요. 네트워크를 확인하고 다시 시도해 주세요.' };
  }
  return { type: 'fail', code: errorCode, message: typeof message === 'string' && message.trim() ? message : DEFAULT_FAIL_MESSAGE };
}

// success·fail 주소에서 결과를 꺼낸다. 우리 주소가 아니면 null
// expectedCustomerKey: 등록창을 연 값. 다른 값이 돌아오면 서버로 보내지 않고 실패로 처리한다
export function parseBillingRedirect(url: string, expectedCustomerKey: string): BillingResult | null {
  const path = pathOf(url);
  if (path === BILLING_SUCCESS_URL) {
    const query = queryOf(url);
    const authKey = query.authKey?.trim();
    if (!authKey || query.customerKey !== expectedCustomerKey) {
      return { type: 'fail', code: 'INVALID_BILLING_RESULT', message: '카드 등록 결과를 확인하지 못했어요. 처음부터 다시 시도해 주세요.' };
    }
    return { type: 'success', authKey, customerKey: expectedCustomerKey };
  }
  if (path === BILLING_FAIL_URL) {
    const query = queryOf(url);
    return billingResultFromError(query.code, query.message);
  }
  return null;
}

// WebView가 이동하려는 주소를 판별한다 (onShouldStartLoadWithRequest에서 쓴다)
export function classifyBillingNavigation(url: string, expectedCustomerKey: string): BillingNavigation {
  const result = parseBillingRedirect(url, expectedCustomerKey);
  if (result) return { action: 'result', result };
  // 등록창 HTML 자체(baseUrl)와 빈 페이지는 그대로 둔다
  if (url === 'about:blank' || pathOf(url) === BILLING_PAGE_ORIGIN || pathOf(url) === BILLING_PAGE_ORIGIN + '/') {
    return { action: 'load' };
  }
  const scheme = /^([a-z][a-z0-9+.-]*):/i.exec(url)?.[1]?.toLowerCase();
  if (scheme === 'https') return { action: 'load' };
  if (!scheme || ['http', 'javascript', 'data', 'file', 'about', 'blob'].includes(scheme)) return { action: 'block' };
  // intent://, 카드사 앱 스킴(kb-acp:// 등), market:// → 기기 앱으로 넘긴다
  return { action: 'external', url };
}

// Android intent:// 주소를 앱 스킴 주소로 바꾼다. 바꿀 수 없으면 Play 스토어 주소(패키지가 있으면)를 준다
// 예: intent://pay?x=1#Intent;scheme=kb-acp;package=com.kbcard.cxh.appcard;end;
//   → { appUrl: 'kb-acp://pay?x=1', fallbackUrl: 'market://details?id=com.kbcard.cxh.appcard' }
export function convertIntentUrl(url: string): { appUrl: string | null; fallbackUrl: string | null } {
  if (!url.toLowerCase().startsWith('intent:')) return { appUrl: url, fallbackUrl: null };
  const hashIndex = url.indexOf('#Intent;');
  const body = (hashIndex >= 0 ? url.slice(0, hashIndex) : url).replace(/^intent:(\/\/)?/i, '');
  const params: Record<string, string> = {};
  if (hashIndex >= 0) {
    for (const part of url.slice(hashIndex + '#Intent;'.length).split(';')) {
      const equals = part.indexOf('=');
      if (equals > 0) params[part.slice(0, equals)] = part.slice(equals + 1);
    }
  }
  const appUrl = params.scheme ? `${params.scheme}://${body}` : null;
  let fallbackUrl: string | null = null;
  if (params['S.browser_fallback_url']) {
    try { fallbackUrl = decodeURIComponent(params['S.browser_fallback_url']); } catch { fallbackUrl = null; }
  }
  if (!fallbackUrl && params.package) fallbackUrl = `market://details?id=${params.package}`;
  return { appUrl, fallbackUrl };
}
