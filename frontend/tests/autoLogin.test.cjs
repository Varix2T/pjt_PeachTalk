const assert = require('node:assert/strict');
const test = require('node:test');
const { createServices, response } = require('./helpers/loadServices.cjs');

const KEY = 'peachtalk.refreshToken';
const member = { memberId: 17, email: 'fan@example.test', nickname: '팬', birthday: '2000-01-02',
  profileImageUrl: null, backgroundImageUrl: null, statusMessage: '', planCode: 'FREE', createdAt: '2026-11-03T10:00:00+09:00' };
const tokens = (name) => ({ accessToken: `${name}-access`, refreshToken: `${name}-refresh` });
// 기기 저장은 응답을 기다리지 않고 순서대로 처리되므로 남은 작업을 모두 흘려보낸다.
const flush = () => new Promise((resolve) => setImmediate(resolve));

// 휴대폰 환경에서 세션이 비어 있는 상태로 시작한다.
// 세션을 비우며 예약된 저장소 삭제가 끝난 뒤 테스트가 저장소를 채우도록 기다린다.
async function phone(fetcher) {
  const h = createServices(fetcher, 'android');
  const auth = h.load('src/services/authService.ts').authService;
  h.config.setSessionTokens(null);
  await flush();
  return { ...h, auth };
}

test('login saves the refresh token, rotation overwrites it and logout removes it', async () => {
  let expired = true;
  const h = await phone(async (url, options) => {
    if (url.endsWith('/auth/login')) return response({ member, tokens: tokens('login') });
    if (url.endsWith('/auth/reissue')) {
      assert.deepEqual(JSON.parse(options.body), { refreshToken: 'login-refresh' });
      return response(tokens('rotated'));
    }
    if (url.endsWith('/members/me')) {
      if (options.headers.Authorization === 'Bearer login-access' && !expired) assert.fail('stale access token reused');
      if (options.headers.Authorization === 'Bearer login-access' && expired) {
        expired = false;
        return response({ code: 'ACCESS_TOKEN_EXPIRED', message: '만료' }, 401);
      }
      return response(member);
    }
    if (url.endsWith('/auth/logout')) {
      assert.deepEqual(JSON.parse(options.body), { refreshToken: 'rotated-refresh' });
      return response(null, 204);
    }
    assert.fail(url);
  });
  await h.auth.login({ email: member.email, password: 'test-only' });
  await flush();
  // 로그인 직후 프로필 조회에서 만료 → 재발급까지 일어나므로 회전된 값이 저장돼 있어야 한다.
  assert.equal(h.secureStore.get(KEY), 'rotated-refresh');
  await h.auth.logout();
  await flush();
  assert.equal(h.secureStore.has(KEY), false);
});

test('restoreSession reissues with the stored token, keeps the rotated one and loads the profile', async () => {
  const calls = [];
  const h = await phone(async (url, options) => {
    calls.push(url);
    if (url.endsWith('/auth/reissue')) {
      assert.equal(options.headers.Authorization, undefined);
      assert.deepEqual(JSON.parse(options.body), { refreshToken: 'stored-refresh' });
      return response(tokens('restored'));
    }
    if (url.endsWith('/members/me')) {
      assert.equal(options.headers.Authorization, 'Bearer restored-access');
      return response(member);
    }
    assert.fail(url);
  });
  h.secureStore.set(KEY, 'stored-refresh');
  const session = await h.auth.restoreSession();
  await flush();
  assert.equal(session.user.id, '17');
  assert.equal(h.config.API_CONFIG.authToken, 'restored-access');
  assert.equal(h.secureStore.get(KEY), 'restored-refresh');
  assert.deepEqual(calls.map((url) => url.replace(/^.*\/api/, '')), ['/auth/reissue', '/members/me']);
});

test('restoreSession without a stored token makes no request', async () => {
  const h = await phone(() => assert.fail('no request expected'));
  assert.equal(await h.auth.restoreSession(), null);
});

test('a rejected stored token is removed so the next launch shows login', async () => {
  const h = await phone(async () => response({ code: 'INVALID_REFRESH_TOKEN', message: '다시 로그인해 주세요.' }, 401));
  h.secureStore.set(KEY, 'used-refresh');
  assert.equal(await h.auth.restoreSession(), null);
  await flush();
  assert.equal(h.secureStore.has(KEY), false);
  assert.equal(h.config.API_CONFIG.authToken, null);
});

test('a network failure keeps the stored token for the next launch', async () => {
  const h = await phone(async () => { throw new TypeError('Network request failed'); });
  h.secureStore.set(KEY, 'stored-refresh');
  assert.equal(await h.auth.restoreSession(), null);
  await flush();
  assert.equal(h.secureStore.get(KEY), 'stored-refresh');
});

test('if the profile cannot load after reissue, the rotated token stays saved but the session is not opened', async () => {
  const h = await phone(async (url) => {
    if (url.endsWith('/auth/reissue')) return response(tokens('restored'));
    throw new TypeError('Network request failed');
  });
  h.secureStore.set(KEY, 'stored-refresh');
  assert.equal(await h.auth.restoreSession(), null);
  await flush();
  // 이전 토큰은 서버에서 폐기됐으므로 새 토큰을 남겨야 다음 실행에 복원할 수 있다.
  assert.equal(h.secureStore.get(KEY), 'restored-refresh');
  assert.equal(h.config.API_CONFIG.authToken, null);
});

test('web does not persist tokens', async () => {
  const h = createServices(async (url) => {
    if (url.endsWith('/auth/login')) return response({ member, tokens: tokens('web') });
    if (url.endsWith('/members/me')) return response(member);
    assert.fail(url);
  }, 'web');
  const auth = h.load('src/services/authService.ts').authService;
  await auth.login({ email: member.email, password: 'test-only' });
  await flush();
  assert.equal(h.secureStore.size, 0);
  assert.equal(await auth.restoreSession(), null);
});
