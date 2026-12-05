const assert = require('node:assert/strict');
const { test } = require('node:test');
const { createServices, response } = require('./helpers/loadServices.cjs');

const character = { id: '42', name: '새 캐릭터', englishName: 'New', shortBio: '', bio: '', themeColor: '#123456', bgmAvailable: true };

test('BGM uses server character ID and fresh bearer token only on the configured API', async () => {
  const calls = [];
  const app = createServices((url, options) => {
    calls.push(url);
    if (url.endsWith('/auth/reissue')) return response({ accessToken: 'new-access', refreshToken: 'new-refresh' });
    if (options.headers.Authorization === 'Bearer test-access') return response({ code: 'ACCESS_TOKEN_EXPIRED' }, 401);
    return response(character);
  });
  const source = await app.load('src/services/bgmService.ts').getBgmSource('42');
  assert.deepEqual(source, { uri: 'https://api.example.test/api/characters/42/bgm', headers: { Authorization: 'Bearer new-access' } });
  assert.equal(calls.filter(url => url.endsWith('/characters/42')).length, 2);
});

test('unconfigured BGM has no bundled-character fallback', async () => {
  const app = createServices(() => response({ ...character, bgmAvailable: false }));
  await assert.rejects(app.load('src/services/bgmService.ts').getBgmSource('42'), error => error.code === 'NOT_FOUND');
});

test('leaving the room while metadata is loading prevents a playback source being returned', async () => {
  const controller = new AbortController();
  const app = createServices(() => { controller.abort(); return response(character); });
  await assert.rejects(app.load('src/services/bgmService.ts').getBgmSource('42', controller.signal), error => error.code === 'REQUEST_CANCELLED');
});

test('character code or arbitrary URL cannot become a playback request', async () => {
  const app = createServices();
  await assert.rejects(app.load('src/services/bgmService.ts').getBgmSource('https://outside.example/audio'), error => error.code === 'INVALID_RESPONSE');
});

test('local BGM requires both a development build and explicit opt-in', (t) => {
  const originalDev = global.__DEV__;
  const originalFlag = process.env.EXPO_PUBLIC_USE_LOCAL_BGM;
  t.after(() => {
    if (originalDev === undefined) delete global.__DEV__;
    else global.__DEV__ = originalDev;
    if (originalFlag === undefined) delete process.env.EXPO_PUBLIC_USE_LOCAL_BGM;
    else process.env.EXPO_PUBLIC_USE_LOCAL_BGM = originalFlag;
  });
  const app = createServices(undefined, 'android', {
    '../../assets/cinema/bgm/ayaa.wav': 101,
    '../../assets/cinema/bgm/komi.wav': 102,
    '../../assets/cinema/bgm/niah.wav': 103,
  });
  const { getDevelopmentBgmSource } = app.load('src/assets/developmentBgm.ts');
  global.__DEV__ = true;
  process.env.EXPO_PUBLIC_USE_LOCAL_BGM = 'true';
  assert.equal(getDevelopmentBgmSource('ayaa'), 101);
  assert.equal(getDevelopmentBgmSource('komi'), 102);
  assert.equal(getDevelopmentBgmSource('niah'), 103);
  assert.equal(getDevelopmentBgmSource('2'), undefined);
  assert.equal(getDevelopmentBgmSource('external-character'), undefined);
  assert.equal(getDevelopmentBgmSource(), undefined);
  global.__DEV__ = false;
  assert.equal(getDevelopmentBgmSource('komi'), undefined);
  global.__DEV__ = true;
  process.env.EXPO_PUBLIC_USE_LOCAL_BGM = 'false';
  assert.equal(getDevelopmentBgmSource('komi'), undefined);
  delete process.env.EXPO_PUBLIC_USE_LOCAL_BGM;
  assert.equal(getDevelopmentBgmSource('komi'), undefined);
});

test('local BGM shows controls with no server registration and plays the bundled asset', async (t) => {
  const originalDev = global.__DEV__;
  const originalFlag = process.env.EXPO_PUBLIC_USE_LOCAL_BGM;
  t.after(() => {
    if (originalDev === undefined) delete global.__DEV__;
    else global.__DEV__ = originalDev;
    if (originalFlag === undefined) delete process.env.EXPO_PUBLIC_USE_LOCAL_BGM;
    else process.env.EXPO_PUBLIC_USE_LOCAL_BGM = originalFlag;
  });
  global.__DEV__ = true;
  process.env.EXPO_PUBLIC_USE_LOCAL_BGM = 'true';
  let played = 0, paused = 0, source;
  const player = { replace(value) { source = value; }, play() { played++; }, pause() { paused++; } };
  const react = {
    createElement: (type, props, ...children) => ({ type, props: { ...props, children } }),
    // Saved volume has finished loading at 60% before opening the menu.
    useState: (initial) => [initial === null ? 60 : initial, () => {}],
    useRef: (value) => ({ current: value }),
    useEffect() {},
  };
  const app = createServices(undefined, 'android', {
    react,
    '@react-navigation/native': { useIsFocused: () => true },
    '@react-native-async-storage/async-storage': { setItem: async () => {} },
    'react-native': { StyleSheet: { create: value => value }, Switch: 'Switch', View: 'View' },
    'expo-audio': { useAudioPlayer: () => player, useAudioPlayerStatus: () => ({ playing: false, isBuffering: false }) },
    '../../theme/colors': { colors: {} },
    '../common/AppText': { Text: 'Text' },
    '../common/PopupMenu': { PopupMenu: 'PopupMenu' },
    '../../services/bgmService': { getBgmSource: () => assert.fail('Local playback must use the bundled source') },
    '../../state/noticeStore': { showNotice: () => assert.fail('Unexpected playback error') },
    '../../assets/cinema/bgm/komi.wav': 102,
  });
  const { CinemaBgmButton } = app.load('src/components/chat/CinemaBgmButton.tsx');
  const toggle = CinemaBgmButton({ characterId: '2', characterCode: 'komi', bgmAvailable: false, menuVisible: true,
    menuTop: 80, onCloseMenu() {}, onOpenRoomSettings() {} });
  assert.equal(typeof toggle.type, 'function');
  const menu = toggle.type(toggle.props);
  const bgmSwitch = menu.props.children[0].props.children[0].props.children[1];
  assert.equal(bgmSwitch.type, 'Switch');
  assert.equal(bgmSwitch.props.disabled, false);
  await bgmSwitch.props.onValueChange(true);
  assert.equal(source, 102);
  assert.equal(player.volume, 0.6);
  assert.equal(player.loop, true);
  assert.equal(played, 1);
  await bgmSwitch.props.onValueChange(false);
  assert.equal(paused, 1);
});
