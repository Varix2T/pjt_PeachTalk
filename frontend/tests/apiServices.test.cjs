const assert = require('node:assert/strict');
const test = require('node:test');
const { createServices, response } = require('./helpers/loadServices.cjs');

const member = { memberId: 17, email: 'fan@example.test', nickname: '팬', birthday: '2000-01-02',
  profileImageUrl: null, backgroundImageUrl: null, statusMessage: '', planCode: 'FREE', createdAt: '2026-11-03T10:00:00+09:00' };
const message = (id, sender = 'ai') => ({ id, characterId: '42', sender, text: '안녕',
  createdAt: '2026-11-03T10:00:00+09:00', status: 'sent', voiceState: 'none', emotion: sender === 'ai' ? 'happy' : null });
const current = { planCode: 'PRO', status: 'ACTIVE', startedAt: '2026-11-03T10:00:00+09:00',
  expiresAt: null, autoRenew: true, nextBillingAt: null, card: { cardId: 3, company: '카드', maskedNumber: '1234-****' } };

test('login maps member/tokens, fetches full profile and logout handles 204', async () => {
  const calls = [];
  const h = createServices(async (url, options) => {
    calls.push({ url, options });
    if (url.endsWith('/auth/login')) return response({ member: { memberId: 17, nickname: '팬' },
      tokens: { accessToken: 'new-access', refreshToken: 'new-refresh' } });
    if (url.endsWith('/members/me')) return response(member);
    if (url.endsWith('/auth/logout')) return response(null, 204);
    assert.fail(url);
  });
  const auth = h.load('src/services/authService.ts').authService;
  const session = await auth.login({ email: member.email, password: 'test-only' });
  assert.equal(session.user.name, member.nickname);
  assert.equal(session.user.id, '17');
  assert.equal(session.user.membershipTier, 'FREE');
  assert.equal(calls[0].options.headers.Authorization, undefined);
  assert.equal(calls[1].options.headers.Authorization, 'Bearer new-access');
  await auth.logout();
  assert.deepEqual(JSON.parse(calls[2].options.body), { refreshToken: 'new-refresh' });
  assert.equal(h.config.API_CONFIG.authToken, null);
});

test('signup sends JSON request part with birthday and explicit agreements, never fabricates consent', async () => {
  let calls = 0;
  const h = createServices(async (url, options) => {
    calls++;
    assert.ok(url.endsWith('/auth/signup'));
    assert.equal(options.headers['Content-Type'], undefined);
    assert.equal(options.headers.Authorization, undefined);
    const part = options.body.get('request');
    assert.equal(part.type, 'application/json');
    const payload = JSON.parse(await part.text());
    assert.equal(payload.nickname, '팬');
    assert.equal(payload.birthday, '2000-01-02');
    assert.deepEqual(payload.agreements.map(x => x.agreed), [true, true]);
    assert.equal('name' in payload, false);
    return response({ member, tokens: { accessToken: 'joined-access', refreshToken: 'joined-refresh' } });
  });
  const auth = h.load('src/services/authService.ts').authService;
  const input = { email: member.email, password: 'test-only', name: '팬', birthday: '2000-01-02', agreements: [
    { termsType: 'TERMS_OF_SERVICE', version: 'test-version', agreed: true },
    { termsType: 'PRIVACY_POLICY', version: 'test-version', agreed: true },
  ] };
  await assert.rejects(auth.register({ ...input, agreements: [] }), error => error.code === 'INVALID_REQUEST');
  assert.equal(calls, 0);
  assert.equal((await auth.register(input)).user.id, '17');
  assert.equal(calls, 1);
});

test('an older login response cannot replace a newer account session', async () => {
  let finish;
  const h = createServices(async (url) => {
    assert.ok(url.endsWith('/auth/login'));
    return new Promise(resolve => { finish = resolve; });
  });
  const auth = h.load('src/services/authService.ts').authService;
  const pending = auth.login({ email: member.email, password: 'test-only' });
  h.config.setSessionTokens({ accessToken: 'other-account', refreshToken: 'other-refresh' });
  finish(response({ member, tokens: { accessToken: 'stale-access', refreshToken: 'stale-refresh' } }));
  await assert.rejects(pending, error => error.code === 'SESSION_CHANGED');
  assert.equal(h.config.API_CONFIG.authToken, 'other-account');
});

test('logout uses the rotated refresh token after access expiry', async () => {
  const logoutBodies = [];
  const h = createServices(async (url, options) => {
    if (url.endsWith('/auth/reissue')) return response({ accessToken: 'rotated-access', refreshToken: 'rotated-refresh' });
    assert.ok(url.endsWith('/auth/logout'));
    logoutBodies.push(JSON.parse(options.body));
    return logoutBodies.length === 1 ? response({ code: 'ACCESS_TOKEN_EXPIRED', message: 'Expired' }, 401) : response(null, 204);
  });
  await h.load('src/services/authService.ts').authService.logout();
  assert.deepEqual(logoutBodies, [{ refreshToken: 'test-refresh' }, { refreshToken: 'rotated-refresh' }]);
  assert.equal(h.config.API_CONFIG.authToken, null);
});

test('native multipart preserves Korean JSON and images without writing credentials to a file', async () => {
  const previous = global.FormData;
  class NativeForm { constructor() { this.parts = []; } append(...part) { this.parts.push(part); } }
  global.FormData = NativeForm;
  try {
    const h = createServices(undefined, 'android');
    const { multipartRequest } = h.load('src/services/multipart.ts');
    const input = { nickname: '희연🍑', password: 'not-a-real-password' };
    const form = await multipartRequest(input, { profileImage: 'file:///photo.png' });
    // expo/fetch는 { uri } 파트를 지원하지 않으므로 bytes()로 내용을 주는 파트여야 한다.
    const [jsonName, json] = form.parts[0];
    assert.equal(jsonName, 'request');
    assert.equal('uri' in json, false);
    assert.equal(json.name, 'request.json');
    assert.equal(json.type, 'application/json');
    assert.deepEqual(JSON.parse(Buffer.from(await json.bytes()).toString('utf8')), input);
    const [imageName, image] = form.parts[1];
    assert.equal(imageName, 'profileImage');
    assert.equal('uri' in image, false);
    assert.equal(image.name, 'profileImage.png');
    assert.equal(image.type, 'image/png');
    assert.equal(typeof image.bytes, 'function');
  } finally { global.FormData = previous; }
});

test('concurrent expired requests share one refresh and both use rotated access token', async () => {
  let refreshes = 0;
  const h = createServices(async (url, options) => {
    if (url.endsWith('/auth/reissue')) {
      refreshes++;
      assert.equal(options.headers.Authorization, undefined);
      assert.deepEqual(JSON.parse(options.body), { refreshToken: 'test-refresh' });
      await new Promise(resolve => setImmediate(resolve));
      return response({ accessToken: 'rotated-access', refreshToken: 'rotated-refresh' });
    }
    return options.headers.Authorization === 'Bearer rotated-access' ? response({ ok: true })
      : response({ code: 'ACCESS_TOKEN_EXPIRED', message: 'Expired' }, 401);
  });
  const { apiRequest } = h.load('src/services/apiClient.ts');
  assert.deepEqual(await Promise.all([apiRequest('/first'), apiRequest('/second')]), [{ ok: true }, { ok: true }]);
  assert.equal(refreshes, 1);
  assert.equal(h.config.getRefreshToken(), 'rotated-refresh');
});

test('failed refresh clears session but an older refresh cannot overwrite a new login', async () => {
  const h = createServices(async (url) => url.endsWith('/auth/reissue')
    ? response({ code: 'INVALID_REFRESH_TOKEN', message: 'Log in again' }, 401)
    : response({ code: 'ACCESS_TOKEN_EXPIRED', message: 'Expired' }, 401));
  const { apiRequest } = h.load('src/services/apiClient.ts');
  await assert.rejects(apiRequest('/members/me'), error => error.code === 'INVALID_REFRESH_TOKEN');
  assert.equal(h.config.API_CONFIG.authToken, null);
  let finishRefresh;
  const other = createServices(async (url) => url.endsWith('/auth/reissue')
    ? new Promise(resolve => { finishRefresh = resolve; })
    : response({ code: 'ACCESS_TOKEN_EXPIRED', message: 'Expired' }, 401));
  const pending = other.load('src/services/apiClient.ts').apiRequest('/members/me');
  await new Promise(resolve => setImmediate(resolve));
  other.config.setSessionTokens({ accessToken: 'other-account', refreshToken: 'other-refresh' });
  finishRefresh(response({ accessToken: 'stale-access', refreshToken: 'stale-refresh' }));
  await assert.rejects(pending, error => error.code === 'SESSION_CHANGED');
  assert.equal(other.config.API_CONFIG.authToken, 'other-account');
});

test('HTTP errors retain code/status; generation failures and timeouts never trigger automatic POST retries', async () => {
  let calls = 0;
  const h = createServices(async () => { calls++; return response({ code: 'AI_TIMEOUT', message: '잠시 후 다시 시도해주세요.' }, 504); });
  const { apiRequest } = h.load('src/services/apiClient.ts');
  await assert.rejects(apiRequest('/chats/42/messages', { method: 'POST', json: {} }), error =>
    error.code === 'AI_TIMEOUT' && error.status === 504 && error.message === '잠시 후 다시 시도해주세요.');
  assert.equal(calls, 1);
  h.setFetch((_url, options) => new Promise((_resolve, reject) => {
    calls++;
    options.signal.addEventListener('abort', () => reject(new Error('aborted')));
  }));
  await assert.rejects(apiRequest('/slow', { timeoutMs: 5 }), error => error.code === 'REQUEST_TIMEOUT');
  assert.equal(calls, 2);
});

test('invalid base URL is rejected before fetch and caller cancellation is distinguished', async () => {
  const h = createServices();
  const { apiRequest } = h.load('src/services/apiClient.ts');
  h.config.API_CONFIG.baseUrl = '';
  await assert.rejects(apiRequest('/health'), error => error.code === 'API_NOT_CONFIGURED');
  h.config.API_CONFIG.baseUrl = 'https://api.example.test/api';
  h.setFetch((_url, options) => new Promise((_resolve, reject) => {
    options.signal.addEventListener('abort', () => reject(new Error('cancelled')));
  }));
  const controller = new AbortController();
  const request = apiRequest('/slow', { signal: controller.signal });
  controller.abort();
  await assert.rejects(request, error => error.code === 'REQUEST_CANCELLED');
});

test('search keeps newest order; context and history use distinct cursor and after directions', async () => {
  const urls = [];
  const h = createServices(async (url) => {
    urls.push(url);
    if (url.includes('/search?')) return response({ items: [message('30'), message('20')], nextCursor: '20' });
    if (url.includes('/context')) return response({ items: [message('19'), message('20'), message('21')], previousCursor: '19', nextCursor: '21' });
    return response({ items: [message('22')], nextCursor: null });
  });
  const chat = h.load('src/services/chatService.ts').chatService;
  const search = await chat.searchMessages('42', '  안녕 & hi  ', { cursor: '31', limit: 20 });
  assert.deepEqual(search.items.map(x => x.id), ['30', '20']);
  assert.ok(urls[0].endsWith('/chats/42/messages/search?q=' + encodeURIComponent('안녕 & hi') + '&cursor=31&limit=20'));
  const context = await chat.getMessageContext('42', '20', 10);
  assert.deepEqual(context.items.map(x => x.id), ['19', '20', '21']);
  await chat.getMessagePage('42', { cursor: context.previousCursor });
  await chat.getMessagePage('42', { after: context.nextCursor });
  assert.ok(urls[2].endsWith('/messages?cursor=19'));
  assert.ok(urls[3].endsWith('/messages?after=21'));
  const before = urls.length;
  await assert.rejects(chat.getMessagePage('42', { cursor: '19', after: '21' }));
  await assert.rejects(chat.searchMessages('42', '  '));
  await assert.rejects(chat.getMessagePage('42', { limit: 51 }));
  assert.equal(urls.length, before);
});

// 캐릭터 이벤트 공지 (S15P31C109-419). 공지는 관리자 문구 그대로, 링크는 https만, 이상한 링크는 빼고 공지는 유지
test('messages read character event notices; link only when https and well-formed; text kept as written', async () => {
  const withEvent = (id, event, extra = {}) => ({ ...message(id), event, ...extra });
  const h = createServices(async () => response({ items: [
    message('1'),
    withEvent('2', { link: { url: 'https://example.com/mv', label: 'MV 보기' } }, { text: '새 MV {공개}!' }),
    withEvent('3', { link: null }),
    withEvent('4', { link: { url: 'http://example.com', label: '보기' } }),
    withEvent('5', { link: { url: 'https://example.com', label: '  ' } }),
    withEvent('6', null),
    { ...message('7', 'user'), event: { link: null } },
  ], nextCursor: null }));
  const page = await h.load('src/services/chatService.ts').chatService.getMessagePage('42');
  const events = Object.fromEntries(page.items.map(item => [item.id, item.event]));
  assert.equal(events['1'], null);   // 예전 서버처럼 필드가 없으면 일반 메시지
  assert.deepEqual(events['2'], { link: { url: 'https://example.com/mv', label: 'MV 보기' } });
  assert.equal(page.items.find(item => item.id === '2').text, '새 MV {공개}!');
  assert.deepEqual(events['3'], { link: null });
  assert.deepEqual(events['4'], { link: null });
  assert.deepEqual(events['5'], { link: null });
  assert.equal(events['6'], null);
  assert.equal(events['7'], null);   // 사용자 메시지는 공지가 아니다
});

test('chat list and open chat read hidden character name, photo and flag; older server defaults them', async () => {
  const session = (extra) => ({ characterId: '42', lastMessage: message('9'), unreadCount: 1,
    updatedAt: '2026-11-03T10:00:00+09:00', ...extra });
  let body = [
    session({ characterName: '루미', characterProfileImageUrl: 'https://api.example.test/api/images/characters/42/gallery/a.png', characterHidden: true }),
    session({ characterId: '43', characterName: '코미', characterProfileImageUrl: null, characterHidden: false }),
    session({ characterId: '44' }),
  ];
  const h = createServices(async (url, options) => response(options?.method === 'POST' ? body[0] : body));
  const chat = h.load('src/services/chatService.ts').chatService;
  const [hidden, visible, older] = await chat.getChats();
  assert.deepEqual([hidden.characterName, hidden.characterHidden], ['루미', true]);
  assert.equal(hidden.characterProfileImageUrl, 'https://api.example.test/api/images/characters/42/gallery/a.png');
  assert.deepEqual([visible.characterName, visible.characterProfileImageUrl, visible.characterHidden], ['코미', null, false]);
  assert.deepEqual([older.characterName, older.characterProfileImageUrl, older.characterHidden], [null, null, false]);
  assert.equal((await chat.openChat('42')).characterHidden, true);
  for (const broken of [{ characterHidden: 'true' }, { characterName: 7 }, { characterProfileImageUrl: 'javascript:alert(1)' }]) {
    body = [session(broken)];
    await assert.rejects(chat.getChats(), error => error.code === 'INVALID_RESPONSE');
  }
});

test('send request preserves clientMessageId, returns both server messages and retains AI emotion', async () => {
  const h = createServices(async (url, options) => {
    assert.ok(url.endsWith('/chats/42/messages'));
    assert.deepEqual(JSON.parse(options.body), { text: '안녕', clientMessageId: 'client-17' });
    return response({ clientMessageId: 'client-17', userMessage: message('100', 'user'), aiMessage: message('101') });
  });
  const result = await h.load('src/services/chatService.ts').chatService.sendMessage({ characterId: '42', text: '안녕', clientMessageId: 'client-17' });
  assert.equal(result.userMessage.id, '100');
  assert.equal(result.aiMessage.emotion, 'happy');
});

test('send response remainingQuota is read when present and rejected when malformed', async () => {
  let quota;
  const h = createServices(async () => response({ clientMessageId: 'client-17', userMessage: message('100', 'user'),
    aiMessage: message('101'), ...(quota === undefined ? {} : { remainingQuota: quota }) }));
  const chat = h.load('src/services/chatService.ts').chatService;
  const send = () => chat.sendMessage({ characterId: '42', text: '안녕', clientMessageId: 'client-17' });
  quota = 7;
  assert.equal((await send()).remainingQuota, 7);
  quota = 0;
  assert.equal((await send()).remainingQuota, 0);
  quota = undefined;
  assert.equal((await send()).remainingQuota, null);
  quota = -1;
  await assert.rejects(send(), error => error.code === 'INVALID_RESPONSE');
});

test('today usage reads the CHAT limit and treats a plan without one as zero', async () => {
  let usages;
  const h = createServices(async (url) => {
    assert.ok(url.endsWith('/subscriptions/me/usage'));
    return response({ planCode: 'PRO', usageDate: '2026-11-06', resetsAt: '2026-11-07T00:00:00+09:00', usages });
  });
  const service = h.load('src/services/subscriptionService.ts').subscriptionService;
  usages = [{ usageType: 'TTS', limit: 20, used: 1, remaining: 19 }, { usageType: 'CHAT', limit: 100, used: 98, remaining: 2 }];
  assert.deepEqual(await service.getTodayUsage(),
    { planCode: 'PRO', resetsAt: '2026-11-07T00:00:00+09:00', chat: { limit: 100, used: 98, remaining: 2 } });
  usages = [];
  assert.equal((await service.getTodayUsage()).chat, null);
  usages = [{ usageType: 'CHAT', limit: 100, used: 1, remaining: '99' }];
  await assert.rejects(service.getTodayUsage(), error => error.code === 'INVALID_RESPONSE');
});

test('explicit message retry reuses the original ID and is unavailable after session change', async () => {
  const sent = [];
  const h = createServices(async (_url, options) => {
    sent.push(JSON.parse(options.body));
    if (sent.length === 1) return response({ code: 'AI_SERVICE_ERROR', message: 'Unavailable' }, 502);
    return response({ clientMessageId: 'same-id', userMessage: message('100', 'user'), aiMessage: message('101') });
  });
  const chat = h.load('src/services/chatService.ts').chatService;
  await assert.rejects(chat.sendMessage({ characterId: '42', text: '안녕', clientMessageId: 'same-id' }));
  assert.equal(sent.length, 1);
  const retried = await chat.retryMessage('42', 'same-id');
  assert.equal(retried.userMessage.id, '100');
  assert.equal(retried.aiMessage.id, '101');
  assert.deepEqual(sent[0], sent[1]);
  h.config.setSessionTokens(null);
  await assert.rejects(chat.retryMessage('42', 'same-id'));
  assert.equal(sent.length, 2);
});

test('profile patch uses nickname/removal flags and leaves birthday immutable', async () => {
  let calls = 0;
  const h = createServices(async (url, options) => {
    calls++;
    assert.ok(url.endsWith('/members/me'));
    assert.equal(options.method, 'PATCH');
    assert.equal(options.headers['Content-Type'], undefined);
    const json = JSON.parse(await options.body.get('request').text());
    assert.deepEqual(json, { nickname: '새 이름', statusMessage: '', removeProfileImage: true });
    assert.equal(options.body.get('backgroundImage'), null);
    return response({ ...member, nickname: '새 이름' });
  });
  const profile = h.load('src/services/profileService.ts').profileService;
  await assert.rejects(profile.updateProfile({ birthday: '2001-01-01' }));
  assert.equal(calls, 0);
  assert.equal((await profile.updateProfile({ name: '새 이름', statusMessage: '', avatarImageUri: null, backgroundImageUri: 'https://images.example.test/existing.jpg' })).name, '새 이름');
});

test('subscription wrappers use actual routes and require explicit billing authorization', async () => {
  const calls = [];
  const h = createServices(async (url, options) => {
    calls.push({ url, options });
    if (url.endsWith('/plans')) return response({ plans: [{ planCode: 'PRO', name: 'Pro', monthlyPrice: 9900, limits: { chatDaily: 100, ttsDaily: 20, unknownDaily: 5 } }] });
    if (url.endsWith('/cards') && options.method === 'GET') return response({ cards: [{ cardId: 3, company: '카드', maskedNumber: '1234-****', inUse: false, billingKey: 'discard' }] });
    if (url.endsWith('/cards/3')) return response(null, 204);
    if (url.endsWith('/payments/orders')) return response({ orderId: 'order-1', orderName: 'Pro', planCode: 'PRO', amount: 9900, customerKey: 'customer-test' });
    return response(current);
  });
  const sub = h.load('src/services/subscriptionService.ts').subscriptionService;
  const [plan] = await sub.getPlans();
  assert.equal(plan.priceText, '9,900원');
  // 서버 한도 키 ttsDaily를 음성 한도로 표시하고, 모르는 키는 표시하지 않는다 (S15P31C109-293)
  assert.deepEqual(plan.benefits, ['월 채팅 100회', '월 음성 20회']);
  assert.equal('billingKey' in (await sub.getCards())[0], false);
  assert.equal((await sub.subscribeWithSavedCard('PRO', '3')).planCode, 'PRO');
  assert.deepEqual(JSON.parse(calls[3].options.body), { orderId: 'order-1', cardId: '3' });
  await sub.getMySubscription();
  const cancelled = await sub.cancelSubscription();
  await sub.deleteCard('3');
  assert.ok(calls[5].url.endsWith('/subscriptions/me/cancel'));
  assert.equal(calls[5].options.method, 'POST');
  assert.equal(cancelled.planCode, 'PRO'); // 남은 유료 기간을 임의로 FREE로 바꾸지 않는다.
  assert.equal(calls[6].options.method, 'DELETE');
  // Free 선택으로 해지하던 requestSubscribe는 없앴다 (S15P31C109-290)
  assert.equal('requestSubscribe' in sub, false);
});

test('my subscription keeps renewalPending and treats an older server without it as false', async () => {
  let body = { ...current, renewalPending: true, expiresAt: '2026-11-06T00:00:00+09:00' };
  const h = createServices(async () => response(body));
  const { subscriptionService } = h.load('src/services/subscriptionService.ts');
  const pending = await subscriptionService.getMySubscription();
  assert.equal(pending.renewalPending, true);
  assert.equal(pending.planCode, 'PRO');
  body = { ...current };
  assert.equal((await subscriptionService.getMySubscription()).renewalPending, false);
  body = { ...current, renewalPending: 'yes' };
  await assert.rejects(subscriptionService.getMySubscription());
});

test('cancel errors reload the subscription only when the server state differs from the screen', async () => {
  const h = createServices();
  const { describeCancelError } = h.load('src/services/subscriptionService.ts');
  const { ApiError } = h.load('src/services/apiClient.ts');
  assert.deepEqual(describeCancelError(new ApiError('NO_PAID_SUBSCRIPTION', 'm', 409)), { message: '해지할 유료 구독이 없어요.', shouldReload: true });
  assert.deepEqual(describeCancelError(new ApiError('ALREADY_CANCELED', 'm', 409)), { message: '이미 해지 예약된 구독이에요.', shouldReload: true });
  assert.deepEqual(describeCancelError(new ApiError('MEMBER_SUSPENDED', '이용이 제한된 회원입니다.', 403)), { message: '이용이 제한된 회원입니다.', shouldReload: false });
  assert.deepEqual(describeCancelError('oops'), { message: '구독을 해지하지 못했어요.', shouldReload: false });
});

// ===== 즉시 해지 (S15P31C109-388, 서버 SUB-6·SUB-7) =====

const preview = { planCode: 'PRO', paidAmount: 4900, periodStartedAt: '2026-11-01T00:00:00+09:00',
  periodEndsAt: '2026-12-01T00:00:00+09:00', remainingDays: 20, totalDays: 30, refundAmount: 3266 };
const terminated = { planCode: 'FREE', status: null, startedAt: null, expiresAt: null, autoRenew: false,
  nextBillingAt: null, card: null, renewalPending: false };

test('terminate preview calls GET and reads the refund quote without changing anything', async () => {
  const calls = [];
  const h = createServices(async (url, options) => { calls.push({ url, options }); return response(preview); });
  const result = await h.load('src/services/subscriptionService.ts').subscriptionService.getTerminatePreview();
  assert.ok(calls[0].url.endsWith('/subscriptions/me/terminate/preview'));
  assert.equal(calls[0].options.method, 'GET');
  assert.deepEqual(result, preview);
});

test('terminate preview rejects bad numbers and impossible quotes', async () => {
  const load = (body) => createServices(async () => response(body))
    .load('src/services/subscriptionService.ts').subscriptionService.getTerminatePreview();
  const invalid = error => error.code === 'INVALID_RESPONSE';
  await assert.rejects(load({ ...preview, refundAmount: '3,266원' }), invalid);
  await assert.rejects(load({ ...preview, remainingDays: -1 }), invalid);
  await assert.rejects(load({ ...preview, remainingDays: 31 }), invalid);
  await assert.rejects(load({ ...preview, refundAmount: 5000 }), invalid);
  await assert.rejects(load({ ...preview, planCode: 'VIP' }), invalid);
  // 남은 일수가 0이면 환불 없음 (정상 응답)
  assert.equal((await load({ ...preview, remainingDays: 0, refundAmount: 0 })).refundAmount, 0);
});

test('terminate posts once with a long timeout and returns FREE subscription with the refund', async () => {
  const calls = [];
  const h = createServices(async (url, options) => {
    calls.push({ url, options });
    return response({ subscription: terminated, refund: { refundId: 5, amount: 3266, status: 'DONE' } });
  });
  const { subscriptionService, TERMINATE_TIMEOUT_MS } = h.load('src/services/subscriptionService.ts');
  const result = await subscriptionService.terminateSubscription();
  assert.equal(calls.length, 1);
  assert.ok(calls[0].url.endsWith('/subscriptions/me/terminate'));
  assert.equal(calls[0].options.method, 'POST');
  assert.equal(TERMINATE_TIMEOUT_MS, 60000);
  assert.equal(result.subscription.planCode, 'FREE');
  assert.equal(result.subscription.status, null);
  assert.deepEqual(result.refund, { refundId: '5', amount: 3266, status: 'DONE' });
});

test('terminate reads processing, failed and no refund, and rejects an unknown refund status', async () => {
  const load = (refund) => createServices(async () => response({ subscription: terminated, refund }))
    .load('src/services/subscriptionService.ts').subscriptionService.terminateSubscription();
  assert.equal((await load({ refundId: 5, amount: 3266, status: 'REQUESTED' })).refund.status, 'REQUESTED');
  assert.equal((await load({ refundId: 5, amount: 3266, status: 'FAILED' })).refund.status, 'FAILED');
  assert.equal((await load(null)).refund, null);
  await assert.rejects(load({ refundId: 5, amount: 3266, status: 'CANCELED' }), error => error.code === 'INVALID_RESPONSE');
});

test('terminate errors reload when the server state may differ, including timeouts', async () => {
  const h = createServices();
  const { describeTerminateError } = h.load('src/services/subscriptionService.ts');
  const { ApiError } = h.load('src/services/apiClient.ts');
  assert.deepEqual(describeTerminateError(new ApiError('NO_PAID_SUBSCRIPTION', 'm', 409)), { message: '해지할 유료 구독이 없어요.', shouldReload: true });
  assert.deepEqual(describeTerminateError(new ApiError('RENEWAL_PAYMENT_IN_PROGRESS', 'm', 409)),
    { message: '자동 갱신 결제를 확인하고 있어요. 잠시 후 다시 시도해 주세요.', shouldReload: true });
  // 시간 초과·연결 끊김은 서버에서 해지됐을 수 있다 → 다시 해지하지 말고 다시 불러온다
  assert.equal(describeTerminateError(new ApiError('REQUEST_TIMEOUT', 'm')).shouldReload, true);
  assert.equal(describeTerminateError(new ApiError('NETWORK_ERROR', 'm')).shouldReload, true);
  assert.deepEqual(describeTerminateError(new ApiError('MEMBER_SUSPENDED', '이용이 제한된 회원입니다.', 403)), { message: '이용이 제한된 회원입니다.', shouldReload: false });
  assert.deepEqual(describeTerminateError('oops'), { message: '구독을 해지하지 못했어요.', shouldReload: false });
});

test('server dates show the +09:00 calendar date as sent, not converted to the device time zone', async () => {
  const h = createServices();
  const { formatServerDate } = h.load('src/services/subscriptionService.ts');
  assert.equal(formatServerDate('2026-11-06T00:00:00+09:00'), '2026.11.06'); // UTC로 바꾸면 11.05가 된다
  assert.equal(formatServerDate('2026-12-06T23:59:59+09:00'), '2026.12.06');
  assert.equal(formatServerDate(null), '-');
  assert.equal(formatServerDate('invalid'), '-');
});

test('new card subscription sends the order customerKey with the authKey and waits longer than normal requests', async () => {
  const calls = [];
  // 모든 응답을 30ms 늦춘다. 중간에 끊기면(abort) 실제 fetch처럼 실패한다
  const slow = (data, signal) => new Promise((resolve, reject) => {
    const timer = setTimeout(() => resolve(response(data)), 30);
    signal?.addEventListener('abort', () => { clearTimeout(timer); reject(new Error('aborted')); }, { once: true });
  });
  const h = createServices(async (url, options) => {
    calls.push({ url, options });
    if (url.endsWith('/payments/orders')) return slow({ orderId: 'order-9', orderName: 'Max', planCode: 'MAX', amount: 14900, customerKey: 'cus_test_9' }, options.signal);
    return slow(current, options.signal);
  });
  const sub = h.load('src/services/subscriptionService.ts');
  const ready = await sub.subscriptionService.createOrder('MAX');
  h.config.API_CONFIG.timeoutMs = 5; // 일반 요청은 30ms 응답을 못 기다린다
  await assert.rejects(sub.subscriptionService.getMySubscription(), { code: 'REQUEST_TIMEOUT' });
  assert.equal(sub.START_SUBSCRIPTION_TIMEOUT_MS, 60000);
  const subscription = await sub.subscriptionService.subscribeWithNewCard(ready, 'auth-key-1'); // 구독 시작은 별도 대기 시간
  assert.equal(subscription.planCode, 'PRO');
  const start = calls.find((call) => call.url.endsWith('/subscriptions'));
  assert.deepEqual(JSON.parse(start.options.body), { orderId: 'order-9', customerKey: 'cus_test_9', authKey: 'auth-key-1' });
  const before = calls.length;
  await assert.rejects(sub.subscriptionService.subscribeWithNewCard(ready, ' '));
  assert.equal(calls.length, before); // 빈 authKey는 서버로 보내지 않는다
});

test('saved card subscription creates an order and starts with the card id', async () => {
  const calls = [];
  const h = createServices(async (url, options) => {
    calls.push({ url, options });
    if (url.endsWith('/payments/orders')) return response({ orderId: 'order-2', orderName: 'Pro', planCode: 'PRO', amount: 9900, customerKey: 'cus_2' });
    return response(current);
  });
  const sub = h.load('src/services/subscriptionService.ts').subscriptionService;
  await sub.subscribeWithSavedCard('PRO', '7');
  assert.deepEqual(JSON.parse(calls[0].options.body), { planCode: 'PRO' });
  assert.deepEqual(JSON.parse(calls[1].options.body), { orderId: 'order-2', cardId: '7' });
});

test('subscribe errors are grouped by how the screen should react', async () => {
  const h = createServices();
  const { describeSubscribeError } = h.load('src/services/subscriptionService.ts');
  const { ApiError } = h.load('src/services/apiClient.ts');
  const kind = (code, status) => describeSubscribeError(new ApiError(code, 'server message', status)).kind;
  assert.equal(kind('PAYMENT_FAILED', 402), 'cardRejected');
  assert.equal(kind('PG_UNAVAILABLE', 502), 'pending');
  assert.equal(kind('REQUEST_TIMEOUT'), 'pending');
  assert.equal(kind('NETWORK_ERROR'), 'pending');
  assert.equal(kind('ALREADY_SUBSCRIBED', 409), 'alreadySubscribed');
  // 플랜을 바꾸려면 결제 내역에서 즉시 해지부터 하라고 안내한다 (S15P31C109-388)
  assert.equal(describeSubscribeError(new ApiError('ALREADY_SUBSCRIBED', 'server message', 409)).message,
    '이미 유료 플랜을 이용 중이에요. 결제 내역에서 해지 후 다시 결제해 주세요.');
  assert.equal(kind('VALIDATION_FAILED', 400), 'restart');
  assert.equal(kind('ORDER_NOT_FOUND', 404), 'restart');
  const other = describeSubscribeError(new ApiError('PLAN_NOT_FOUND', '플랜을 찾을 수 없습니다.', 404));
  assert.deepEqual(other, { kind: 'other', message: '플랜을 찾을 수 없습니다.' });
  assert.equal(describeSubscribeError('oops').kind, 'other');
});

test('card delete errors reload the list only when the server card state changed', async () => {
  const h = createServices();
  const { describeCardDeleteError } = h.load('src/services/subscriptionService.ts');
  const { ApiError } = h.load('src/services/apiClient.ts');
  const describe = (code, status, message = 'server message') => describeCardDeleteError(new ApiError(code, message, status));
  assert.deepEqual(describe('CARD_IN_USE', 409), { message: '자동 결제에 사용 중인 카드는 삭제할 수 없어요.', shouldReload: true });
  assert.deepEqual(describe('CARD_NOT_FOUND', 404), { message: '이미 삭제된 카드예요.', shouldReload: true });
  assert.deepEqual(describe('PG_UNAVAILABLE', 502, '결제사 응답이 없습니다.'), { message: '결제사 응답이 없습니다.', shouldReload: false });
  assert.deepEqual(describeCardDeleteError('oops'), { message: '카드를 삭제하지 못했어요.', shouldReload: false });
});

test('payment history calls GET /payments by page and parses items with nullable card', async () => {
  const urls = [];
  const h = createServices(async (url) => {
    urls.push(url);
    return response({ page: 1, size: 20, hasNext: true, items: [
      { paymentId: 31, orderName: '피치톡 Pro 1개월', planCode: 'PRO', amount: 9900, type: 'RENEWAL',
        approvedAt: '2026-11-06T14:30:12+09:00', card: { company: '신한', maskedNumber: '1234****5678' }, refundStatus: 'DONE' },
      { paymentId: 30, orderName: '피치톡 Pro 1개월', planCode: 'PRO', amount: 9900, type: 'FIRST',
        approvedAt: '2026-10-06T09:05:00+09:00', card: null, refundStatus: null },
      { paymentId: 29, orderName: '피치톡 Max 1개월', planCode: 'MAX', amount: 19900, type: 'FIRST',
        approvedAt: '2026-09-06T09:05:00+09:00', card: { company: null, maskedNumber: '1111****2222' } },
    ] });
  });
  const result = await h.load('src/services/subscriptionService.ts').subscriptionService.getPaymentHistory(1);
  assert.ok(urls[0].endsWith('/payments?page=1&size=20'));
  assert.equal(result.page, 1);
  assert.equal(result.hasNext, true);
  assert.deepEqual(result.items.map(item => [item.paymentId, item.type, item.amount]),
    [['31', 'RENEWAL', 9900], ['30', 'FIRST', 9900], ['29', 'FIRST', 19900]]);
  assert.equal(result.items[1].card, null);
  assert.deepEqual(result.items[2].card, { company: null, maskedNumber: '1111****2222' });
  // 환불 상태 (S15P31C109-388). 보내지 않는 예전 서버(29번)는 환불 없음으로 본다
  assert.deepEqual(result.items.map(item => item.refundStatus), ['DONE', null, null]);
});

test('payment history rejects unknown type, bad amount, missing hasNext and a bad page', async () => {
  const item = { paymentId: 1, orderName: '피치톡 Pro 1개월', planCode: 'PRO', amount: 9900, type: 'FIRST',
    approvedAt: '2026-11-06T14:30:12+09:00', card: null };
  const load = (body) => createServices(async () => response(body))
    .load('src/services/subscriptionService.ts').subscriptionService.getPaymentHistory();
  const invalid = error => error.code === 'INVALID_RESPONSE';
  await assert.rejects(load({ items: [{ ...item, type: 'REFUND' }], hasNext: false }), invalid);
  await assert.rejects(load({ items: [{ ...item, amount: '9,900원' }], hasNext: false }), invalid);
  await assert.rejects(load({ items: [item] }), invalid);
  await assert.rejects(load({ items: [{ ...item, refundStatus: 'REFUNDED' }], hasNext: false }), invalid);
  const empty = await load({ items: [], page: 0, size: 20, hasNext: false });
  assert.deepEqual(empty, { items: [], page: 0, hasNext: false });
  const h = createServices(async () => assert.fail('must not call the server'));
  await assert.rejects(h.load('src/services/subscriptionService.ts').subscriptionService.getPaymentHistory(-1), invalid);
});

test('server date time keeps the +09:00 wall clock', async () => {
  const { formatServerDateTime } = createServices().load('src/services/subscriptionService.ts');
  assert.equal(formatServerDateTime('2026-11-06T14:30:12+09:00'), '2026.11.06 14:30');
  assert.equal(formatServerDateTime(null), '-');
  assert.equal(formatServerDateTime('2026-11-06'), '-');
});

test('voice request failures propagate and chat reset remains unsupported', async () => {
  const h = createServices();
  const chat = h.load('src/services/chatService.ts').chatService;
  await assert.rejects(chat.requestAudioUrl('42', '100'));
  assert.throws(() => chat.resetChat('42'));
});

// ===== 비밀번호 재설정 (S15P31C109-344, 서버 AUTH-8·AUTH-9) =====

test('password reset request sends trimmed email without token and handles 204', async () => {
  const calls = [];
  const h = createServices(async (url, options) => {
    calls.push({ url, options });
    return response(null, 204);
  });
  const auth = h.load('src/services/authService.ts').authService;

  await auth.requestPasswordReset('  fan@example.test ');

  assert.ok(calls[0].url.endsWith('/auth/password-reset/request'));
  assert.equal(calls[0].options.method, 'POST');
  assert.equal(calls[0].options.headers.Authorization, undefined);
  assert.deepEqual(JSON.parse(calls[0].options.body), { email: 'fan@example.test' });
});

test('password reset request passes 429 code and message through', async () => {
  const h = createServices(async () => response(
    { code: 'PASSWORD_RESET_TOO_MANY_REQUESTS', message: '잠시 후 다시 요청해 주세요.' }, 429));
  const auth = h.load('src/services/authService.ts').authService;

  await assert.rejects(auth.requestPasswordReset('fan@example.test'), (error) =>
    error.code === 'PASSWORD_RESET_TOO_MANY_REQUESTS' && error.status === 429
    && error.message === '잠시 후 다시 요청해 주세요.');
});

test('password reset confirm sends email, code and new password without token and keeps session', async () => {
  const calls = [];
  const h = createServices(async (url, options) => {
    calls.push({ url, options });
    return response(null, 204);
  });
  const auth = h.load('src/services/authService.ts').authService;

  await auth.resetPassword({ email: ' fan@example.test ', code: ' 012345 ', newPassword: 'test-only1' });

  assert.ok(calls[0].url.endsWith('/auth/password-reset/confirm'));
  assert.equal(calls[0].options.method, 'POST');
  assert.equal(calls[0].options.headers.Authorization, undefined);
  // 코드는 0으로 시작해도 그대로 문자열로 보낸다
  assert.deepEqual(JSON.parse(calls[0].options.body),
    { email: 'fan@example.test', code: '012345', newPassword: 'test-only1' });
  // 토큰을 주지 않는 API라 앱의 세션 값은 바꾸지 않는다
  assert.equal(h.config.API_CONFIG.authToken, 'test-access');
});

test('password reset confirm passes invalid code and validation errors through', async () => {
  let reply = response({ code: 'INVALID_RESET_CODE', message: '인증 코드가 올바르지 않거나 만료되었어요. 코드를 다시 요청해 주세요.' }, 400);
  const h = createServices(async () => reply);
  const auth = h.load('src/services/authService.ts').authService;
  const params = { email: 'fan@example.test', code: '123456', newPassword: 'test-only1' };

  await assert.rejects(auth.resetPassword(params), (error) =>
    error.code === 'INVALID_RESET_CODE' && error.status === 400);

  reply = response({ code: 'VALIDATION_FAILED', message: '비밀번호는 영문과 숫자를 포함해 8자 이상으로 입력해 주세요.' }, 400);
  await assert.rejects(auth.resetPassword(params), (error) =>
    error.code === 'VALIDATION_FAILED' && error.message.startsWith('비밀번호는'));
});
