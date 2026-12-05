const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const test = require('node:test');
const vm = require('node:vm');
const ts = require('typescript');

function load(relative) {
  const source = fs.readFileSync(path.join(__dirname, '..', relative), 'utf8');
  const js = ts.transpileModule(source, { compilerOptions: { module: ts.ModuleKind.CommonJS } }).outputText;
  const module = { exports: {} };
  new Function('require', 'module', 'exports', js)((id) => assert.fail('Unexpected import ' + id), module, module.exports);
  return module.exports;
}
const billing = load('src/services/tossBilling.ts');
const CUSTOMER = 'cus_6b1f0c4e2a9d4f7e8c3b5a1d';
const success = (query) => billing.BILLING_SUCCESS_URL + '?' + query;
const fail = (query) => billing.BILLING_FAIL_URL + '?' + query;

// 등록창 HTML의 인라인 스크립트를 실행해 SDK 호출 인자와 오류 보고를 확인한다
function runInlineScript(html, { TossPayments }) {
  const script = /<script>([\s\S]*?)<\/script>/.exec(html)[1];
  const messages = [];
  const context = { TossPayments, Promise, JSON, window: { ReactNativeWebView: { postMessage: (m) => messages.push(JSON.parse(m)) } } };
  vm.createContext(context);
  vm.runInContext(script + '\nopenBillingAuth();', context);
  return messages;
}

test('HTML calls requestBillingAuth with the card method, our redirect URLs and the given keys', () => {
  const calls = [];
  const html = billing.buildBillingAuthHtml('test_ck_abc', CUSTOMER);
  assert.match(html, /<script src="https:\/\/js\.tosspayments\.com\/v2\/standard"/);
  runInlineScript(html, { TossPayments: (key) => ({ payment: ({ customerKey }) => ({
    // vm 안에서 만든 객체는 프로토타입이 달라서 JSON으로 옮겨 비교한다
    requestBillingAuth: (options) => { calls.push({ key, customerKey, options: JSON.parse(JSON.stringify(options)) }); return Promise.resolve(); },
  }) }) });
  assert.deepEqual(calls, [{ key: 'test_ck_abc', customerKey: CUSTOMER, options: {
    method: 'CARD', successUrl: billing.BILLING_SUCCESS_URL, failUrl: billing.BILLING_FAIL_URL,
  } }]);
});

test('HTML escapes keys so they cannot break out of the script tag', () => {
  const html = billing.buildBillingAuthHtml('test_ck_</script><b>', CUSTOMER);
  assert.doesNotMatch(html, /<\/script><b>/);
  assert.throws(() => billing.buildBillingAuthHtml(' ', CUSTOMER), /클라이언트 키/);
  assert.throws(() => billing.buildBillingAuthHtml('test_ck_abc', ''), /고객 정보/);
});

test('HTML reports SDK failures to the app instead of hanging', async () => {
  const thrown = runInlineScript(billing.buildBillingAuthHtml('test_ck_abc', CUSTOMER), {
    TossPayments: () => { throw Object.assign(new Error('bad key'), { code: 'INVALID_CLIENT_KEY' }); },
  });
  assert.deepEqual(thrown, [{ code: 'INVALID_CLIENT_KEY', message: 'bad key' }]);
  const rejected = runInlineScript(billing.buildBillingAuthHtml('test_ck_abc', CUSTOMER), {
    TossPayments: () => ({ payment: () => ({ requestBillingAuth: () => Promise.reject({ code: 'USER_CANCEL', message: '취소' }) }) }),
  });
  await new Promise((resolve) => setImmediate(resolve));
  assert.deepEqual(rejected, [{ code: 'USER_CANCEL', message: '취소' }]);
});

test('success redirect returns the authKey only for the customerKey the window was opened with', () => {
  assert.deepEqual(billing.parseBillingRedirect(success(`customerKey=${CUSTOMER}&authKey=bln_a%2Bb`), CUSTOMER),
    { type: 'success', authKey: 'bln_a+b', customerKey: CUSTOMER });
  assert.equal(billing.parseBillingRedirect(success(`customerKey=other&authKey=bln_x`), CUSTOMER).type, 'fail');
  assert.equal(billing.parseBillingRedirect(success(`customerKey=${CUSTOMER}`), CUSTOMER).type, 'fail');
  assert.equal(billing.parseBillingRedirect(success(`customerKey=${CUSTOMER}&authKey=%E0%A4%A`), CUSTOMER).type, 'fail');
});

test('fail redirect separates user cancel from errors and falls back to a default message', () => {
  assert.deepEqual(billing.parseBillingRedirect(fail('code=PAY_PROCESS_CANCELED&message=x'), CUSTOMER), { type: 'cancel' });
  assert.deepEqual(billing.parseBillingRedirect(fail('code=REJECT_CARD_COMPANY&message=%EA%B1%B0%EC%A0%88'), CUSTOMER),
    { type: 'fail', code: 'REJECT_CARD_COMPANY', message: '거절' });
  const noMessage = billing.parseBillingRedirect(fail('code=UNKNOWN'), CUSTOMER);
  assert.equal(noMessage.code, 'UNKNOWN');
  assert.ok(noMessage.message.length > 0);
  assert.equal(billing.billingResultFromError(undefined, undefined).code, billing.BILLING_SDK_ERROR);
});

test('navigation: our redirects become results, toss https pages load, app schemes go outside, the rest is blocked', () => {
  assert.equal(billing.classifyBillingNavigation(success(`customerKey=${CUSTOMER}&authKey=k`), CUSTOMER).action, 'result');
  assert.equal(billing.classifyBillingNavigation(billing.BILLING_PAGE_ORIGIN + '/', CUSTOMER).action, 'load');
  assert.equal(billing.classifyBillingNavigation('about:blank', CUSTOMER).action, 'load');
  assert.equal(billing.classifyBillingNavigation('https://pay.toss.im/billing', CUSTOMER).action, 'load');
  assert.deepEqual(billing.classifyBillingNavigation('kb-acp://pay', CUSTOMER), { action: 'external', url: 'kb-acp://pay' });
  assert.equal(billing.classifyBillingNavigation('intent://pay#Intent;scheme=ispmobile;end;', CUSTOMER).action, 'external');
  for (const url of ['http://evil.test', 'javascript:alert(1)', 'data:text/html,x', 'file:///etc/hosts', 'not a url']) {
    assert.equal(billing.classifyBillingNavigation(url, CUSTOMER).action, 'block', url);
  }
});

test('intent URLs convert to the app scheme with a store or browser fallback', () => {
  assert.deepEqual(billing.convertIntentUrl('intent://pay?x=1#Intent;scheme=kb-acp;package=com.kbcard.cxh.appcard;end;'),
    { appUrl: 'kb-acp://pay?x=1', fallbackUrl: 'market://details?id=com.kbcard.cxh.appcard' });
  assert.deepEqual(billing.convertIntentUrl('intent://x#Intent;S.browser_fallback_url=https%3A%2F%2Fm.card.test;end;'),
    { appUrl: null, fallbackUrl: 'https://m.card.test' });
  assert.deepEqual(billing.convertIntentUrl('ispmobile://pay'), { appUrl: 'ispmobile://pay', fallbackUrl: null });
});
