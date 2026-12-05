const assert = require('node:assert/strict');
const test = require('node:test');
const { createServices, response } = require('./helpers/loadServices.cjs');

const settle = () => new Promise(resolve => setImmediate(resolve));

function harness(initial = { pushEnabled: true, proactiveEnabled: true }, stored = new Map(), server = { settings: { ...initial } }, storageOverrides = {}) {
  const slots = [], notices = [], writes = [];
  const controls = {};
  let index = 0, effects = [], memberId = '7';
  const react = {
    useState(initial) {
      const slot = index++;
      if (!(slot in slots)) slots[slot] = initial;
      return [slots[slot], value => { slots[slot] = typeof value === 'function' ? value(slots[slot]) : value; }];
    },
    useRef(initial) {
      const slot = index++;
      return slots[slot] ||= { current: initial };
    },
    useCallback(callback, dependencies) {
      const slot = index++;
      if (!slots[slot] || dependencies.some((value, i) => value !== slots[slot].dependencies[i])) {
        slots[slot] = { callback, dependencies };
      }
      return slots[slot].callback;
    },
  };
  const app = createServices(async (_url, options) => {
    if (options.method === 'PATCH') {
      const patch = JSON.parse(options.body);
      writes.push(patch);
      await controls.beforeWrite?.(patch);
      Object.assign(server.settings, patch);
    }
    return response(server.settings);
  }, 'android', {
    react,
    '@react-navigation/native': { useFocusEffect(callback) {
      const slot = index++;
      const previous = slots[slot];
      if (previous?.callback !== callback) effects.push(() => {
        previous?.cleanup?.();
        slots[slot] = { callback, cleanup: callback() };
      });
    } },
    '@react-native-async-storage/async-storage': {
      getItem: async key => stored.get(key) ?? null,
      setItem: async (key, value) => { stored.set(key, value); },
      removeItem: async key => { stored.delete(key); },
      ...storageOverrides,
    },
    './noticeStore': { showNotice: message => notices.push(message) },
  });
  const service = app.load('src/services/notificationSettingsService.ts').notificationSettingsService;
  const { useNotificationSettings } = app.load('src/state/useNotificationSettings.ts');
  function render(nextMemberId = memberId) {
    memberId = nextMemberId;
    index = 0;
    effects = [];
    const result = useNotificationSettings(memberId);
    effects.forEach(effect => effect());
    return result;
  }
  return { render, service, stored, server, controls, writes, notices, config: app.config,
    close: () => slots.forEach(slot => slot?.cleanup?.()) };
}

test('pause and resume restore every combination of previous notification settings', async () => {
  for (const pushEnabled of [false, true]) {
    for (const proactiveEnabled of [false, true]) {
      const previous = { pushEnabled, proactiveEnabled };
      const h = harness(previous);
      await h.service.setPaused('7', true, previous);
      assert.deepEqual(h.server.settings, { pushEnabled: false, proactiveEnabled: false });
      assert.deepEqual(JSON.parse(h.stored.get('notification-pause-7')), previous);
      assert.equal((await h.service.getState('7')).paused, true);
      // Repeated pause requests retain the first snapshot.
      await h.service.setPaused('7', true, h.server.settings);
      await h.service.setPaused('7', false, h.server.settings);
      assert.deepEqual(h.server.settings, previous);
      assert.equal(h.stored.has('notification-pause-7'), false);
      assert.equal((await h.service.getState('7')).paused, false);
    }
  }
});

test('paused state and previous selections survive screen remounting', async () => {
  const previous = { pushEnabled: true, proactiveEnabled: false };
  const first = harness(previous);
  first.render();
  await settle();
  await first.render().setPaused(true);
  assert.equal(first.render().paused, true);
  const writeCount = first.writes.length;
  await first.render().updateSettings({ proactiveEnabled: true });
  assert.equal(first.writes.length, writeCount);
  first.close();
  const reopened = harness(previous, first.stored, first.server);
  reopened.render();
  await settle();
  assert.equal(reopened.render().paused, true);
  await reopened.render().setPaused(false);
  assert.deepEqual(reopened.render().settings, previous);
  assert.equal(reopened.render().paused, false);
});

test('storage failure prevents pausing before the previous settings can be saved', async () => {
  const h = harness(undefined, new Map(), undefined, { setItem: async () => { throw new Error('storage failure'); } });
  await assert.rejects(h.service.setPaused('7', true, h.server.settings), /storage failure/);
  assert.equal(h.writes.length, 0);
  assert.deepEqual(h.server.settings, { pushEnabled: true, proactiveEnabled: true });
});

test('a failed pause with an unchanged server clears the unused snapshot on reload', async () => {
  const h = harness();
  h.controls.beforeWrite = () => { throw new Error('connection failure'); };
  await assert.rejects(h.service.setPaused('7', true, h.server.settings), error => error.code === 'NETWORK_ERROR');
  assert.equal((await h.service.getState('7')).paused, false);
  assert.equal(h.stored.has('notification-pause-7'), false);
});

test('a lost pause response can be recovered from the server and the saved snapshot', async () => {
  const previous = { pushEnabled: false, proactiveEnabled: true };
  const h = harness(previous);
  h.controls.beforeWrite = patch => {
    Object.assign(h.server.settings, patch);
    throw new Error('response lost');
  };
  await assert.rejects(h.service.setPaused('7', true, previous));
  assert.equal((await h.service.getState('7')).paused, true);
  delete h.controls.beforeWrite;
  await h.service.setPaused('7', false, h.server.settings);
  assert.deepEqual(h.server.settings, previous);
});

test('a failed resume retains the previous selections for a safe retry', async () => {
  const previous = { pushEnabled: true, proactiveEnabled: false };
  const h = harness(previous);
  await h.service.setPaused('7', true, previous);
  h.controls.beforeWrite = () => { throw new Error('resume failure'); };
  await assert.rejects(h.service.setPaused('7', false, h.server.settings));
  assert.equal((await h.service.getState('7')).paused, true);
  delete h.controls.beforeWrite;
  await h.service.setPaused('7', false, h.server.settings);
  assert.deepEqual(h.server.settings, previous);
});

test('rapid pause presses send one request and a later read waits for the full pause operation', async () => {
  const h = harness();
  h.render();
  await settle();
  const pause = h.render().setPaused;
  await Promise.all([pause(true), pause(true), pause(true)]);
  assert.equal(h.writes.length, 1);
  const read = await h.service.getState('7');
  assert.equal(read.paused, true);
  assert.deepEqual(read.settings, { pushEnabled: false, proactiveEnabled: false });
});

test('account changes keep previous selections isolated by member ID', async () => {
  const h = harness({ pushEnabled: true, proactiveEnabled: false });
  h.render();
  await settle();
  await h.render().setPaused(true);
  h.server.settings = { pushEnabled: true, proactiveEnabled: true };
  h.config.setSessionTokens({ accessToken: 'another-account', refreshToken: 'another-refresh' });
  assert.equal(h.render('8').settings, null);
  await settle();
  assert.equal(h.render().paused, false);
  await h.render().setPaused(true);
  assert.deepEqual(JSON.parse(h.stored.get('notification-pause-7')), { pushEnabled: true, proactiveEnabled: false });
  assert.deepEqual(JSON.parse(h.stored.get('notification-pause-8')), { pushEnabled: true, proactiveEnabled: true });
  await h.render().setPaused(false);
  assert.equal(h.stored.has('notification-pause-7'), true);
  assert.equal(h.stored.has('notification-pause-8'), false);
});

test('legacy off settings and malformed local records keep the server settings authoritative', async () => {
  const off = { pushEnabled: false, proactiveEnabled: false };
  const h = harness(off, new Map([['notification-pause-7', 'invalid json']]));
  assert.deepEqual(await h.service.getState('7'), { settings: off, paused: false });
  assert.equal(h.stored.has('notification-pause-7'), false);
  await assert.rejects(h.service.setPaused('7', false, off), error => error.code === 'INVALID_REQUEST');
  assert.equal(h.writes.length, 0);
});

test('switching accounts during a pending save leaves the new account usable', async () => {
  const h = harness();
  h.render();
  await settle();
  let release;
  const wait = new Promise(resolve => { release = resolve; });
  h.controls.beforeWrite = async () => { await wait; throw new Error('old account request failed'); };
  const pending = h.render().setPaused(true);
  await settle();
  h.config.setSessionTokens({ accessToken: 'new-account', refreshToken: 'new-account-refresh' });
  h.server.settings = { pushEnabled: true, proactiveEnabled: false };
  h.render('8');
  release();
  await pending;
  await settle();
  assert.equal(h.render().ready, true);
  assert.equal(h.render().paused, false);
  assert.deepEqual(h.render().settings, { pushEnabled: true, proactiveEnabled: false });
});
