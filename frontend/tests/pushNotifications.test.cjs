const assert = require('node:assert/strict');
const test = require('node:test');
const { createServices, response } = require('./helpers/loadServices.cjs');

// 푸시 알림 (S15P31C109-280): 기기 토큰 등록·삭제, 알림 탭 → 열 채팅방, 알림 설정 API, 선제발화 409 자동 재전송
// expo-notifications·expo-constants는 대역으로 바꿔 실제 기기·FCM 없이 확인한다

const DEFAULT_ACTION = 'expo.modules.notifications.actions.DEFAULT';

function fakeNotifications({ granted = true, token = 'fcm:token-1' } = {}) {
  const fake = {
    DEFAULT_ACTION_IDENTIFIER: DEFAULT_ACTION,
    AndroidImportance: { HIGH: 4 },
    channels: [], tokenListeners: [], responseListeners: [], handler: null, launched: null, cleared: 0,
    setNotificationChannelAsync: async (id, channel) => { fake.channels.push({ id, ...channel }); },
    requestPermissionsAsync: async () => ({ granted, status: granted ? 'granted' : 'denied' }),
    getDevicePushTokenAsync: async () => ({ type: 'android', data: token }),
    addPushTokenListener: (listener) => { fake.tokenListeners.push(listener); return { remove: () => {} }; },
    setNotificationHandler: (handler) => { fake.handler = handler; },
    getLastNotificationResponse: () => fake.launched,
    clearLastNotificationResponse: () => { fake.cleared++; fake.launched = null; },
    addNotificationResponseReceivedListener: (listener) => {
      fake.responseListeners.push(listener);
      return { remove: () => { fake.responseListeners = fake.responseListeners.filter((x) => x !== listener); } };
    },
  };
  return fake;
}

const constants = (environment) => ({
  default: { executionEnvironment: environment },
  ExecutionEnvironment: { StoreClient: 'storeClient', Standalone: 'standalone', Bare: 'bare' },
});

function harness({ platform = 'android', environment = 'bare', notifications = fakeNotifications(), fetcher } = {}) {
  const calls = [];
  const h = createServices(async (url, options) => {
    calls.push({ url, method: options.method, body: options.body ? JSON.parse(options.body) : undefined });
    return fetcher ? fetcher(url, options) : response(null, 204);
  }, platform, { 'expo-notifications': notifications, 'expo-constants': constants(environment) });
  return { h, calls, notifications, push: h.load('src/services/pushService.ts') };
}

const tapped = (data, actionIdentifier = DEFAULT_ACTION) => ({
  actionIdentifier, notification: { request: { content: { data }, trigger: null } },
});

test('register: creates the channel, asks permission and posts the FCM token as ANDROID', async () => {
  const { calls, notifications, push } = harness();
  await push.pushService.register();
  assert.deepEqual(notifications.channels.map((c) => c.id), ['default']);
  assert.equal(calls.length, 1);
  assert.ok(calls[0].url.endsWith('/members/me/push-tokens'));
  assert.equal(calls[0].method, 'POST');
  assert.deepEqual(calls[0].body, { token: 'fcm:token-1', platform: 'ANDROID' });
  // 토큰이 바뀌면 다시 등록한다
  notifications.tokenListeners[0]({ type: 'android', data: 'fcm:token-2' });
  await new Promise((resolve) => setImmediate(resolve));
  assert.deepEqual(calls[1].body, { token: 'fcm:token-2', platform: 'ANDROID' });
});

test('register does nothing in Expo Go, on web, or when permission is denied', async () => {
  for (const options of [{ environment: 'storeClient' }, { platform: 'web' }, { notifications: fakeNotifications({ granted: false }) }]) {
    const { calls, push } = harness(options);
    await push.pushService.register();
    assert.equal(calls.length, 0, JSON.stringify(Object.keys(options)));
  }
});

test('register swallows server errors so login is never blocked', async () => {
  const { push } = harness({ fetcher: async () => response({ code: 'INTERNAL_ERROR', message: '오류' }, 500) });
  await push.pushService.register();
});

test('unregister deletes the registered token once, URL-encoded, and is a no-op afterwards', async () => {
  const { calls, push } = harness();
  await push.pushService.register();
  await push.pushService.unregister();
  assert.equal(calls[1].method, 'DELETE');
  assert.ok(calls[1].url.endsWith('/members/me/push-tokens/fcm%3Atoken-1'));
  await push.pushService.unregister();
  assert.equal(calls.length, 2);
});

test('logging out elsewhere (session cleared) forgets the token without calling the server', async () => {
  const { h, calls, push } = harness();
  await push.pushService.register();
  h.config.setSessionTokens(null);
  await push.pushService.unregister();
  assert.equal(calls.length, 1);
});

test('tapping a notification remembers its chat until the navigator takes it', () => {
  const { notifications, push } = harness();
  notifications.launched = tapped({ conversationId: '5', characterId: '2', messageId: '1361' });
  let opened = 0;
  const stopListening = push.pushService.listenForNotificationOpens();
  // 앱이 꺼져 있다가 알림으로 열린 경우: 리스너(AppNavigator)가 아직 없어도 기억해 둔다
  assert.equal(notifications.cleared, 1);
  const release = push.setOpenChatListener(() => { opened++; });
  assert.equal(push.takePendingChat(), '2');
  assert.equal(push.takePendingChat(), null);
  // 앱을 쓰는 중에 누른 알림: 등록된 리스너를 바로 부른다
  notifications.responseListeners[0](tapped({ characterId: 3 }));
  assert.equal(opened, 1);
  assert.equal(push.takePendingChat(), '3');
  // 알림 버튼(기본 동작이 아님)이나 잘못된 데이터는 무시한다
  notifications.responseListeners[0](tapped({ characterId: '2' }, 'reply'));
  notifications.responseListeners[0](tapped({ characterId: '../2' }));
  assert.equal(push.takePendingChat(), null);
  release();
  stopListening();
  assert.equal(notifications.responseListeners.length, 0);
});

test('foreground notifications are shown as a banner', async () => {
  const { notifications, push } = harness();
  push.pushService.listenForNotificationOpens();
  const behavior = await notifications.handler.handleNotification();
  assert.equal(behavior.shouldShowBanner, true);
  assert.equal(behavior.shouldShowList, true);
});

test('notification settings: GET parses booleans, PATCH sends only the changed field', async () => {
  const calls = [];
  const h = createServices(async (url, options) => {
    calls.push({ url, method: options.method, body: options.body });
    return response({ pushEnabled: options.method === 'PATCH' ? false : true, proactiveEnabled: true });
  });
  const service = h.load('src/services/notificationSettingsService.ts').notificationSettingsService;
  assert.deepEqual(await service.getSettings(), { pushEnabled: true, proactiveEnabled: true });
  assert.deepEqual(await service.updateSettings({ pushEnabled: false }), { pushEnabled: false, proactiveEnabled: true });
  assert.ok(calls[1].url.endsWith('/members/me/notification-settings'));
  assert.equal(calls[1].method, 'PATCH');
  assert.deepEqual(JSON.parse(calls[1].body), { pushEnabled: false });
  h.setFetch(async () => response({ pushEnabled: 'yes', proactiveEnabled: true }));
  await assert.rejects(service.getSettings(), (error) => error.code === 'INVALID_RESPONSE');
});

test('409 CHAT_PROACTIVE_IN_PROGRESS waits and resends with the retry path; other errors stop at once', async () => {
  const { sendWaitingForProactive } = createServices().load('src/utils/proactiveRetry.ts');
  const busy = Object.assign(new Error('캐릭터가 먼저 말을 거는 중이에요.'), { code: 'CHAT_PROACTIVE_IN_PROGRESS' });
  const sleeps = [];
  const sleep = async (ms) => { sleeps.push(ms); };

  const attempts = [];
  const result = await sendWaitingForProactive(async (attempt) => {
    attempts.push(attempt);
    if (attempt < 2) throw busy;
    return 'sent';
  }, { sleep, delayMs: 3000 });
  assert.equal(result, 'sent');
  assert.deepEqual(attempts, [0, 1, 2]); // 0번은 처음 전송, 1번부터는 같은 clientMessageId로 재전송
  assert.deepEqual(sleeps, [3000, 3000]);

  let other = 0;
  await assert.rejects(sendWaitingForProactive(async () => { other++; throw Object.assign(new Error('x'), { code: 'AI_TIMEOUT' }); }, { sleep }),
    (error) => error.code === 'AI_TIMEOUT');
  assert.equal(other, 1);

  let limited = 0;
  await assert.rejects(sendWaitingForProactive(async () => { limited++; throw busy; }, { sleep, maxAttempts: 4 }), (error) => error === busy);
  assert.equal(limited, 4);

  // 화면을 떠나면 더 기다리지 않는다
  let active = true, left = 0;
  await assert.rejects(sendWaitingForProactive(async () => { left++; throw busy; },
    { sleep: async () => { active = false; }, isActive: () => active }), (error) => error === busy);
  assert.equal(left, 1);
});

test('notification switch mounts with the loaded value and reserves its space while loading', () => {
  const React = require('react');
  const h = createServices(undefined, 'android', {
    react: React,
    'react-native': { View: 'View', TouchableOpacity: 'Button', Switch: 'Switch', ActivityIndicator: 'Spinner',
      Platform: { OS: 'android' }, StyleSheet: { create: value => value } },
    './AppText': { Text: 'Text' },
    './Icon': { Icon: 'Icon' },
  });
  const { SettingsRow } = h.load('src/components/common/SettingsRow.tsx');
  const nodes = node => React.isValidElement(node)
    ? [node, ...React.Children.toArray(node.props.children).flatMap(nodes)] : [];
  const props = { label: '알림 일시정지 설정', hasSwitch: true, switchValue: true };
  const loading = nodes(SettingsRow({ ...props, switchLoading: true, disabled: true }));
  assert.equal(loading.find(node => node.type === 'Switch'), undefined);
  assert.equal(loading.find(node => node.type === 'Spinner').props.accessibilityLabel, '알림 일시정지 설정 불러오는 중');
  const ready = nodes(SettingsRow(props));
  assert.equal(ready.find(node => node.type === 'Spinner'), undefined);
  assert.equal(ready.find(node => node.type === 'Switch').props.value, true);
  const switchArea = list => list.find(node => Array.isArray(node.props.style) && node.props.style[1]?.minWidth === 52);
  assert.deepEqual(switchArea(loading).props.style, switchArea(ready).props.style);
  assert.equal(switchArea(loading).props.style[1].minHeight, 32);
});
