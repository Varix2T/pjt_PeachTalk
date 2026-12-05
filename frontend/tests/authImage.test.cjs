const assert = require('node:assert/strict');
const test = require('node:test');
const { createServices, response } = require('./helpers/loadServices.cjs');

// 테스트 API 주소는 https://api.example.test/api (helpers/loadServices.cjs)
const IMAGE = 'https://api.example.test/api/images/members/17/profile-ab12cd34.png';

function load() {
  const h = createServices();
  return { ...h.load('src/services/authImage.ts'), config: h.config };
}

test('server image API URL gets the current access token', () => {
  const { authImageSource } = load();
  assert.deepEqual(authImageSource(IMAGE), { uri: IMAGE, headers: { Authorization: 'Bearer test-access' } });
});

test('without a token the server image is requested without headers', () => {
  const { authImageSource, config } = load();
  config.setSessionTokens(null, { persist: false });
  assert.deepEqual(authImageSource(IMAGE), { uri: IMAGE });
});

test('the token follows the latest session token', () => {
  const { authImageSource, config } = load();
  config.setSessionTokens({ accessToken: 'next-access', refreshToken: 'next-refresh' }, { persist: false });
  assert.equal(authImageSource(IMAGE).headers.Authorization, 'Bearer next-access');
});

test('local photos and other servers never receive the token', () => {
  const { authImageSource } = load();
  for (const uri of [
    'file:///data/user/0/app/files/profile-images/avatar-1.jpg',
    'https://cdn.example.test/api/images/members/17/profile.png',
    'https://api.example.test.evil.test/api/images/members/17/profile.png',
    'http://api.example.test/api/images/members/17/profile.png',
    'https://api.example.test:8443/api/images/members/17/profile.png',
    'https://user:pw@api.example.test/api/images/members/17/profile.png',
  ]) {
    assert.deepEqual(authImageSource(uri), { uri }, uri);
  }
});

test('only paths under /api/images/ count as the image API', () => {
  const { isApiImageUrl } = load();
  assert.equal(isApiImageUrl(IMAGE), true);
  assert.equal(isApiImageUrl('https://api.example.test/api/images/'), false);
  assert.equal(isApiImageUrl('https://api.example.test/api/images-x/members/17/profile.png'), false);
  assert.equal(isApiImageUrl('https://api.example.test/api/characters/1/profile.png'), false);
  assert.equal(isApiImageUrl('https://api.example.test/images/members/17/profile.png'), false);
  assert.equal(isApiImageUrl('https://api.example.test/api/images/../members/me'), false);
  assert.equal(isApiImageUrl('not a url'), false);
});

test('access token listeners hear login, logout and unsubscribe; the same token is not repeated', () => {
  const { config } = load();
  const seen = [];
  const unsubscribe = config.subscribeAccessToken(() => seen.push(config.getAccessToken()));
  config.setSessionTokens({ accessToken: 'test-access', refreshToken: 'other-refresh' }, { persist: false });
  config.setSessionTokens({ accessToken: 'next-access', refreshToken: 'next-refresh' }, { persist: false });
  config.setSessionTokens(null, { persist: false });
  unsubscribe();
  config.setSessionTokens({ accessToken: 'after-access', refreshToken: 'after-refresh' }, { persist: false });
  assert.deepEqual(seen, ['next-access', null]);
});

test('reissue after ACCESS_TOKEN_EXPIRED notifies listeners with the new token', async () => {
  let reissued = false;
  const h = createServices(async (url, options) => {
    if (url.endsWith('/auth/reissue')) {
      reissued = true;
      return response({ accessToken: 'renewed-access', refreshToken: 'renewed-refresh' });
    }
    if (url.endsWith('/members/me') && options.headers.Authorization === 'Bearer test-access') {
      return response({ code: 'ACCESS_TOKEN_EXPIRED', message: '만료' }, 401);
    }
    return response({ ok: true });
  });
  const seen = [];
  h.config.subscribeAccessToken(() => seen.push(h.config.getAccessToken()));
  await h.load('src/services/apiClient.ts').apiRequest('/members/me');
  assert.equal(reissued, true);
  assert.deepEqual(seen, ['renewed-access']);
  assert.equal(h.load('src/services/authImage.ts').authImageSource(IMAGE).headers.Authorization, 'Bearer renewed-access');
});

test('useAuthImageSource builds the expo-image source from the subscribed token', () => {
  // React 대역: 지금 값을 바로 돌려준다 (구독·메모는 React가 맡는 부분)
  const react = { useSyncExternalStore: (subscribe, get) => get(), useMemo: (make) => make() };
  const h = createServices(undefined, 'web', { react });
  const { useAuthImageSource } = h.load('src/state/useAuthImageSource.ts');
  assert.deepEqual(useAuthImageSource(IMAGE), { uri: IMAGE, headers: { Authorization: 'Bearer test-access' } });
  assert.equal(useAuthImageSource(null), undefined);
  assert.equal(useAuthImageSource(undefined), undefined);
  const local = 'file:///data/user/0/app/files/profile-images/avatar-1.jpg';
  assert.deepEqual(useAuthImageSource(local), { uri: local });
});
