const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const test = require('node:test');
const ts = require('typescript');
const { createServices, response: httpResponse } = require('./helpers/loadServices.cjs');

function load(file, imports) {
  const source = fs.readFileSync(path.join(__dirname, '..', file), 'utf8');
  const js = ts.transpileModule(source, { compilerOptions: {
    module: ts.ModuleKind.CommonJS, jsx: ts.JsxEmit.React, esModuleInterop: true,
  } }).outputText;
  const module = { exports: {} };
  new Function('require', 'module', 'exports', js)((name) => {
    assert.ok(name in imports, `Unexpected import: ${name}`);
    return imports[name];
  }, module, module.exports);
  return module.exports;
}

const character = {
  id: 'external-ip-42', name: 'New character', englishName: 'NEW', role: '', shortBio: '', bio: '',
  themeColor: '#127ACD', profileImageUrl: 'https://images.example.test/new.png',
};
function service(fetch) {
  global.fetch = fetch;
  const harness = createServices((...args) => global.fetch(...args));
  harness.config.API_CONFIG.authToken = 'test-token';
  const api = harness.load('src/services/characterService.ts').characterService;
  return { api, config: harness.config.API_CONFIG };
}
const response = (data) => httpResponse(data);

test('server color and remote image survive without requiring an optional role field', async () => {
  const calls = [];
  const { api } = service(async (...args) => { calls.push(args); return response([{ ...character, outfits: { profile: 'old' } }]); });
  const [result] = await api.getCharacters();
  assert.equal(result.id, character.id);
  assert.equal(result.themeColor, character.themeColor);
  assert.equal(result.profileImageUrl, character.profileImageUrl);
  assert.equal(result.miniImageUrl, null);
  assert.equal(result.unreadCount, 0);
  assert.equal('outfits' in result, false);
  assert.equal(calls[0][0], 'https://api.example.test/api/characters');
  assert.equal(calls[0][1].headers.Authorization, 'Bearer test-token');
  assert.ok(calls[0][1].signal instanceof AbortSignal);
});

test('optional introduction supports external characters without requiring a known character ID', async () => {
  const introduction = {
    headline: 'A new introduction', tags: ['music'], quote: 'A short quote', description: 'A longer introduction',
    details: [{ label: 'Personality', value: 'Calm' }],
  };
  const { api } = service(async () => response([{ ...character, introduction }, { ...character, id: 'without-introduction' }]));
  const [withIntroduction, withoutIntroduction] = await api.getCharacters();
  assert.deepEqual(withIntroduction.introduction, introduction);
  assert.equal(withoutIntroduction.introduction, undefined);
});

test('malformed optional introduction data cannot break character rendering', async () => {
  const { api } = service(async () => response([{ ...character, introduction: {
    headline: 'A new introduction', tags: [null, '', 'music', 42], quote: {}, description: [],
    details: [null, {}, { label: 'Empty', value: '' }, { label: 42, value: 'Invalid' }, { label: 'Personality', value: 'Calm', internal: 'discard' }],
  } }]));
  const [result] = await api.getCharacters();
  assert.deepEqual(result.introduction, {
    headline: 'A new introduction', tags: ['music'], quote: undefined, description: undefined,
    details: [{ label: 'Personality', value: 'Calm' }],
  });
  for (const introduction of [null, false, 'invalid', [], { headline: ' ' }]) {
    global.fetch = async () => response([{ ...character, introduction }]);
    assert.equal((await api.getCharacters())[0].introduction, undefined);
  }
});

test('introduction sections preserve custom tabs and discard malformed or repeated sections', async () => {
  const section = { id: 'external-section', title: 'Custom tab', paragraphs: ['First paragraph'], facts: [{ label: 'Fact', value: 'Value' }] };
  const tagSection = { id: 'speech', title: 'Speech', paragraphs: [], facts: [], tags: ['Calm', 'Short sentences'] };
  const { api } = service(async () => response([{ ...character, introduction: {
    headline: 'Introduction', tags: [], details: [], sections: [
      null, {}, { id: '', title: 'Invalid' }, { id: 'empty', title: 'Empty', paragraphs: [null, ' '] },
      { ...section, paragraphs: [null, 'First paragraph', 42], facts: [null, {}, ...section.facts] },
      { ...section, title: 'Duplicate tab' },
      { ...tagSection, tags: [null, '', 'Calm', 42, 'Short sentences'] },
      { id: 'invalid-tags', title: 'Invalid', tags: [null, '', 42] },
    ],
  } }]));
  assert.deepEqual((await api.getCharacters())[0].introduction.sections, [section, tagSection]);
});

test('HTTP failure and malformed data reject instead of returning mock characters', async () => {
  const { api } = service(async () => httpResponse({ code: 'UPSTREAM_ERROR', message: 'Unavailable' }, 503));
  await assert.rejects(api.getCharacters(), (error) => error.status === 503 && error.code === 'UPSTREAM_ERROR');
  for (const data of [null, {}, [null], [{ ...character, themeColor: 'orange' }],
    [character, character]]) {
    global.fetch = async () => response(data);
    await assert.rejects(api.getCharacters());
  }
});

test('request timeout aborts the fetch', async () => {
  const { api, config } = service((_url, options) => new Promise((_resolve, reject) => {
    options.signal.addEventListener('abort', () => reject(new Error('aborted')), { once: true });
  }));
  config.timeoutMs = 5;
  await assert.rejects(api.getCharacters(), (error) => error.code === 'REQUEST_TIMEOUT');
});

test('character detail uses its own endpoint', async () => {
  const urls = [];
  const { api } = service(async (url) => { urls.push(url); return response(character); });
  assert.equal((await api.getCharacterById(character.id)).id, character.id);
  assert.deepEqual(urls, ['https://api.example.test/api/characters/' + character.id]);
});

test('gallery images work without labels and sort without changing the response', async () => {
  const first = { id: '101', imageUrl: 'https://api.example.test/api/images/characters/42/a.webp', sortOrder: 0, width: 600, height: 800 };
  const second = { id: '102', imageUrl: 'https://images.example.test/b.webp', sortOrder: 1 };
  const galleryImages = [second, first];
  const { api } = service(async () => response({ ...character, galleryImages }));
  assert.deepEqual((await api.getCharacterById(character.id)).galleryImages, [first, second]);
  assert.deepEqual(galleryImages, [second, first]);
});

test('old responses and malformed gallery entries keep the character usable', async () => {
  const valid = { id: '101', imageUrl: 'https://images.example.test/a.webp', sortOrder: 0 };
  const { api } = service(async () => response([{ ...character, galleryImages: [
    null, {}, { ...valid, imageUrl: 'file:///private.png' }, { ...valid, id: 101 },
    { ...valid, id: ' ' }, { ...valid, sortOrder: -1 }, { ...valid, sortOrder: 0.5 },
    { ...valid, width: 0, height: 800 }, { ...valid },
  ] }]));
  assert.deepEqual((await api.getCharacters())[0].galleryImages, [valid]);
  for (const galleryImages of [undefined, null, [], 'invalid']) {
    global.fetch = async () => response([{ ...character, galleryImages }]);
    assert.deepEqual((await api.getCharacters())[0].galleryImages, []);
  }
});

// Lightweight hook harness, matching the existing chatSend regression test.
function hooks({ effects = false } = {}) {
  let slots = [], cursor = 0;
  const pendingEffects = [];
  const React = {
    createElement: (type, props, ...children) => ({ type, props: props || {}, children }),
    createContext: () => ({ Provider: 'Provider' }),
    useState: (value) => {
      const i = cursor++;
      if (!(i in slots)) slots[i] = value;
      return [slots[i], (next) => { slots[i] = typeof next === 'function' ? next(slots[i]) : next; }];
    },
    useRef: (value) => { const i = cursor++; return slots[i] ||= { current: value }; },
    useEffect: (effect, dependencies) => {
      if (!effects) return;
      const i = cursor++;
      const previous = slots[i];
      if (previous && dependencies.every((value, index) => Object.is(value, previous.dependencies[index]))) return;
      const current = { dependencies };
      slots[i] = current;
      pendingEffects.push(() => {
        previous?.cleanup?.();
        current.cleanup = effect();
      });
    },
  };
  return {
    React, render: (component, props) => { cursor = 0; return component(props); },
    flushEffects: () => { pendingEffects.splice(0).forEach(effect => effect()); },
    unmount: () => { slots.forEach(slot => slot?.cleanup?.()); },
    reset: () => { slots = []; cursor = 0; },
  };
}
const native = { Image: 'Image', View: 'View', Text: 'Text', StyleSheet: { create: (s) => s, absoluteFill: {} } };
const colors = { backgroundTertiary: '#FFFFFF', textPrimary: '#111111' };
function find(tree, type) {
  if (!tree || typeof tree !== 'object') return undefined;
  if (tree.type === type) return tree;
  return tree.children.flat(Infinity).map((node) => find(node, type)).find(Boolean);
}

function findAll(tree, type) {
  if (!tree || typeof tree !== 'object') return [];
  return [...(tree.type === type ? [tree] : []), ...tree.children.flat(Infinity).flatMap(node => findAll(node, type))];
}

function chatListHarness(getChats, navigate = () => {}) {
  const { React, render } = hooks();
  let focus;
  // AppContext 대역: 캐릭터 목록에서 찾고, 대화 목록이 숨김으로 알려 준 캐릭터는 따로 보관한다 (405)
  const characters = ['41', '42', '77', 'unopened'].map(id => ({ ...character, id }));
  let hidden = [];
  const applied = [];
  const app = {
    characters, chatRoomSettings: {}, hiddenChatIds: ['77'],
    findCharacter: id => hidden.find(c => c.id === id) ?? characters.find(c => c.id === id),
    applyChatSessions(sessions, complete) {
      applied.push(complete);
      hidden = sessions.filter(s => s.characterHidden).map(s => ({ ...character, id: s.characterId, name: s.characterName, hidden: true }));
    },
  };
  const listeners = new Set();
  const appState = {
    currentState: 'active',
    addEventListener(event, listener) {
      listeners.add(listener);
      return { remove: () => listeners.delete(listener) };
    },
  };
  const screen = load('src/screens/chat/ChatListScreen.tsx', {
    react: { ...React, useCallback: callback => callback },
    'react-native': { ...native, ScrollView: 'ScrollView', RefreshControl: 'RefreshControl', AppState: appState },
    '@react-navigation/native': { useFocusEffect: callback => { focus = callback; } },
    '../../components/common/AppText': { Text: 'Text' },
    '../../state/AppContext': { useApp: () => app },
    '../../navigation/NavigationContext': { useNavigation: () => ({ navigate }) },
    '../../services/chatService': { chatService: { getChats } },
    '../../components/common/AppHeader': { AppHeader: 'AppHeader' },
    '../../components/common/ChatListItem': { ChatListItem: 'ChatListItem' },
    '../../theme/colors': { colors }, '../../theme/spacing': { spacing: {} },
    '../../theme/typography': { fontSize: {}, fontWeight: {} },
  }).ChatListScreen;
  const tree = () => render(screen, {});
  tree();
  return { tree, applied, enter: () => focus(), refresh: () => find(tree(), 'ScrollView').props.refreshControl.props.onRefresh(),
    changeAppState(state) {
      appState.currentState = state;
      for (const listener of listeners) listener(state);
    },
  };
}

test('chat list follows server room order on focus and refresh, excluding hidden and unopened rooms', async () => {
  let sessions = ['42', '77', 'unknown', '41'].map((characterId, index) => ({ characterId, unreadCount: index }));
  const h = chatListHarness(async () => sessions);
  const cleanup = h.enter();
  await new Promise(resolve => setImmediate(resolve));
  let tree = h.tree();
  assert.deepEqual(findAll(tree, 'ChatListItem').map(row => row.props.character.id), ['42', '41']);
  assert.equal(findAll(tree, 'ChatListItem')[1].props.unreadCount, 3);
  sessions = [...sessions].reverse();
  await find(tree, 'ScrollView').props.refreshControl.props.onRefresh();
  assert.deepEqual(findAll(h.tree(), 'ChatListItem').map(row => row.props.character.id), ['41', '42']);
  cleanup();
});

test('chat list keeps a hidden character room as ended, opens it, but does not open its profile', async () => {
  const navigated = [];
  let sessions = [
    { characterId: '42', unreadCount: 0, characterHidden: false },
    { characterId: '90', unreadCount: 1, characterHidden: true, characterName: '루미' },
  ];
  const h = chatListHarness(async () => sessions, (...args) => navigated.push(args));
  const cleanup = h.enter();
  await new Promise(resolve => setImmediate(resolve));
  const rows = findAll(h.tree(), 'ChatListItem');
  assert.deepEqual(rows.map(row => [row.props.character.id, row.props.character.hidden === true]), [['42', false], ['90', true]]);
  assert.deepEqual(h.applied, [true]);
  assert.equal(rows[1].props.onProfilePress, undefined);
  rows[0].props.onProfilePress();
  rows[1].props.onPress();
  assert.deepEqual(navigated, [['CharacterProfile', { characterId: '42' }], ['ChatRoom', { characterId: '90' }]]);
  // 숨김이 풀리면 서버가 characterHidden: false로 보내고, 캐릭터 목록에 아직 없으면 줄이 빠진다
  sessions = [{ characterId: '90', unreadCount: 0, characterHidden: false }];
  await h.refresh();
  assert.deepEqual(findAll(h.tree(), 'ChatListItem'), []);
  cleanup();
});

test('ended chat rows show the ended label, disable the profile button and explain it to screen readers', () => {
  const { React, render } = hooks();
  const { ChatListItem, ENDED_CHAT_LABEL } = load('src/components/common/ChatListItem.tsx', {
    react: React, 'react-native': { ...native, TouchableOpacity: 'Button' }, './AppText': { Text: native.Text },
    './Avatar': { Avatar: 'Avatar' }, '../../theme/colors': { colors },
    '../../theme/spacing': { spacing: {} }, '../../theme/typography': { fontSize: {}, fontWeight: {} },
  });
  const texts = tree => findAll(tree, 'Text').flatMap(node => node.children).filter(text => typeof text === 'string');
  const buttons = tree => findAll(tree, 'Button');
  const ended = render(ChatListItem, { character: { ...character, hidden: true }, unreadCount: 2, onPress() {} });
  assert.ok(texts(ended).includes(ENDED_CHAT_LABEL));
  assert.equal(buttons(ended)[0].props.disabled, true);
  assert.equal(buttons(ended)[1].props.accessibilityLabel, `${character.name} 대화방 열기, ${ENDED_CHAT_LABEL}`);
  assert.equal(buttons(ended)[1].props.accessibilityHint, '안 읽은 메시지 2개, 지난 대화만 볼 수 있어요');
  const open = render(ChatListItem, { character, onPress() {}, onProfilePress() {} });
  assert.ok(!texts(open).includes(ENDED_CHAT_LABEL));
  assert.equal(buttons(open)[0].props.disabled, false);
});

test('chat list polls delayed replies, avoids overlapping polls and pauses while inactive or unfocused', async (t) => {
  t.mock.timers.enable({ apis: ['setInterval'] });
  const pending = [];
  const h = chatListHarness(() => new Promise(resolve => pending.push(resolve)));
  const tick = () => new Promise(resolve => setImmediate(resolve));
  const cleanup = h.enter();
  t.after(cleanup);
  pending[0]([{ characterId: '42', unreadCount: 0 }]);
  await tick();
  t.mock.timers.tick(5000);
  assert.equal(pending.length, 2);
  t.mock.timers.tick(10000);
  assert.equal(pending.length, 2);
  pending[1]([{ characterId: '42', unreadCount: 1 }]);
  await tick();
  assert.equal(findAll(h.tree(), 'ChatListItem')[0].props.unreadCount, 1);
  h.changeAppState('background');
  t.mock.timers.tick(5000);
  assert.equal(pending.length, 2);
  h.changeAppState('active');
  assert.equal(pending.length, 3);
  pending[2]([{ characterId: '42', unreadCount: 2 }]);
  await tick();
  assert.equal(findAll(h.tree(), 'ChatListItem')[0].props.unreadCount, 2);
  cleanup();
  t.mock.timers.tick(5000);
  h.changeAppState('active');
  assert.equal(pending.length, 3);
});

test('chat list ignores older successes, errors and loading completions after newer requests or blur', async () => {
  const pending = [];
  const h = chatListHarness(() => new Promise((resolve, reject) => pending.push({ resolve, reject })));
  const rows = () => findAll(h.tree(), 'ChatListItem').map(row => row.props.character.id);
  const refreshing = () => find(h.tree(), 'ScrollView').props.refreshControl.props.refreshing;
  const hasError = () => findAll(h.tree(), 'Text').some(node => node.props.accessibilityRole === 'alert');
  const tick = () => new Promise(resolve => setImmediate(resolve));
  const cleanup = h.enter(); // A: initial focus load
  const firstRefresh = h.refresh(); // B: newer refresh wins even if A finishes later
  pending[1].resolve([{ characterId: '42', unreadCount: 2 }]);
  await firstRefresh;
  pending[0].resolve([{ characterId: '41', unreadCount: 0 }]);
  await tick();
  assert.deepEqual(rows(), ['42']);
  assert.equal(refreshing(), false);

  const olderRefresh = h.refresh();
  const newerRefresh = h.refresh();
  pending[2].reject(new Error('stale error'));
  await olderRefresh;
  assert.equal(hasError(), false);
  assert.equal(refreshing(), true); // An older finally cannot stop the newer spinner.
  pending[3].resolve([{ characterId: '41', unreadCount: 1 }]);
  await newerRefresh;
  assert.deepEqual(rows(), ['41']);
  assert.equal(refreshing(), false);

  const olderSuccess = h.refresh();
  const newerFailure = h.refresh();
  pending[5].reject(new Error('latest error'));
  await newerFailure;
  assert.equal(hasError(), true);
  pending[4].resolve([{ characterId: '42', unreadCount: 0 }]);
  await olderSuccess;
  assert.deepEqual(rows(), ['41']);
  assert.equal(hasError(), true); // A stale success cannot clear the current error.

  const beforeBlur = h.refresh();
  cleanup();
  pending[6].resolve([{ characterId: '42', unreadCount: 0 }]);
  await beforeBlur;
  assert.deepEqual(rows(), ['41']);
  const leave = h.enter();
  assert.equal(refreshing(), false);
  pending[7].resolve([{ characterId: '42', unreadCount: 0 }]);
  await tick();
  assert.deepEqual(rows(), ['42']);
  assert.equal(hasError(), false);
  leave();
});

test('chat rows show unread counts with a plus prefix and hide the badge after reading', () => {
  const { React, render } = hooks();
  const { ChatListItem } = load('src/components/common/ChatListItem.tsx', {
    react: React, 'react-native': { ...native, TouchableOpacity: 'Button' }, './AppText': { Text: native.Text },
    './Avatar': { Avatar: 'Avatar' }, '../../theme/colors': { colors },
    '../../theme/spacing': { spacing: {} }, '../../theme/typography': { fontSize: {}, fontWeight: {} },
  });
  for (const unreadCount of [1, 2, 12, 123, 0, undefined]) {
    const tree = render(ChatListItem, { character, unreadCount, onPress() {}, onProfilePress() {} });
    const badges = findAll(tree, 'Text').flatMap(node => node.children)
      .filter(text => typeof text === 'string' && text.startsWith('+'));
    assert.deepEqual(badges, unreadCount > 0 ? [`+${unreadCount}`] : []);
    const openButton = findAll(tree, 'Button').find(node => node.props.accessibilityLabel.endsWith('대화방 열기'));
    assert.equal(openButton.props.accessibilityHint, unreadCount > 0 ? `안 읽은 메시지 ${unreadCount}개` : undefined);
  }
});

// useAuthImageSource 대역: 실제 훅처럼 같은 주소면 같은 객체를 돌려준다 (토큰 처리는 authImage.test.cjs에서 확인)
function authImageHook(headers) {
  const cache = new Map();
  const calls = [];
  const useAuthImageSource = (uri) => {
    calls.push(uri);
    if (!uri) return undefined;
    if (!cache.has(uri)) cache.set(uri, headers ? { uri, headers } : { uri });
    return cache.get(uri);
  };
  return { module: { useAuthImageSource }, calls };
}
// Avatar와 CharacterImage는 서버 주소 이미지를 expo-image로 그린다.
const expoImage = { Image: 'RemoteImage' };

test('remote portraits and user avatars show fallbacks on failure and recover when their source changes', () => {
  for (const [file, name] of [
    ['src/components/common/CharacterImage.tsx', 'CharacterImage'],
    ['src/components/common/Avatar.tsx', 'Avatar'],
  ]) {
    const { React, render } = hooks();
    const component = load(file, {
      react: React, 'react-native': native, '../../theme/colors': { colors }, './Icon': { Icon: 'Icon' },
      './AppText': { Text: native.Text }, '../../state/useAuthImageSource': authImageHook().module,
      'expo-image': expoImage,
      '../../assets/characterImages': { characterImages: { [character.id]: 101, 'replacement-id': 102 } },
    })[name];
    const props = (data) => name === 'CharacterImage' ? { character: data } : { name: data.name, imageUrl: data.profileImageUrl, textColor: data.themeColor };
    const image = 'RemoteImage';
    let tree = render(component, props(character));
    assert.equal(find(tree, image).props.source.uri, character.profileImageUrl);
    find(tree, image).props.onError();
    tree = render(component, props(character));
    assert.equal(find(tree, image), undefined);
    assert.equal(find(tree, 'Text').children[0], 'N');
    const changed = { ...character, id: 'replacement-id', profileImageUrl: 'https://images.example.test/replacement.png' };
    assert.equal(find(render(component, props(changed)), image).props.source.uri, changed.profileImageUrl);
  }
});

test('user avatars pass the authenticated image source through and keep local sources first', () => {
  const { React, render } = hooks();
  const hook = authImageHook({ Authorization: 'Bearer test-access' });
  const { Avatar } = load('src/components/common/Avatar.tsx', {
    react: React, 'react-native': native, '../../theme/colors': { colors }, './Icon': { Icon: 'Icon' },
    './AppText': { Text: native.Text }, '../../state/useAuthImageSource': hook.module, 'expo-image': expoImage,
  });
  const serverImage = 'https://api.example.test/api/images/members/17/profile-ab12cd34.png';
  // 서버 주소 이미지는 expo-image(RemoteImage)에 헤더째 넘기고, react-native Image는 쓰지 않는다
  const remote = render(Avatar, { name: '팬', imageUrl: serverImage });
  assert.deepEqual(find(remote, 'RemoteImage').props.source,
    { uri: serverImage, headers: { Authorization: 'Bearer test-access' } });
  assert.equal(find(remote, 'Image'), undefined);
  // 로컬 이미지(imageSource)가 있으면 서버 주소는 쓰지 않고 react-native Image로 그린다
  const local = render(Avatar, { name: '팬', imageUrl: serverImage, imageSource: 101 });
  assert.equal(find(local, 'Image').props.source, 101);
  assert.equal(find(local, 'RemoteImage'), undefined);
  assert.equal(hook.calls.at(-1), null);
  // 주소가 없으면 기본 아이콘
  const empty = render(Avatar, { name: '팬', imageUrl: null, isUserPlaceholder: true });
  assert.equal(find(empty, 'Image'), undefined);
  assert.equal(find(empty, 'RemoteImage'), undefined);
});

test('profile photos use the supplied local fallback when a server image is missing or fails', () => {
  const { React, render } = hooks();
  const hook = authImageHook({ Authorization: 'Bearer test-access' });
  const { CharacterImage } = load('src/components/common/CharacterImage.tsx', {
    react: React, 'react-native': native, '../../theme/colors': { colors }, './AppText': { Text: native.Text },
    'expo-image': expoImage, '../../state/useAuthImageSource': hook.module,
  });
  const props = { character: { ...character, profileImageUrl: null }, fallbackSource: 101 };
  assert.equal(find(render(CharacterImage, props), 'Image').props.source, 101);
  props.character = character;
  let tree = render(CharacterImage, props);
  assert.deepEqual(find(tree, 'RemoteImage').props.source, { uri: character.profileImageUrl, headers: { Authorization: 'Bearer test-access' } });
  find(tree, 'RemoteImage').props.onError();
  tree = render(CharacterImage, props);
  assert.equal(find(tree, 'Image').props.source, 101);
  find(tree, 'Image').props.onError();
  assert.equal(find(render(CharacterImage, props), 'Image'), undefined);
  assert.equal(find(render(CharacterImage, props), 'Text').children[0], 'N');
  props.fallbackSource = 102;
  assert.equal(find(render(CharacterImage, props), 'Image').props.source, 102);
  props.character = { ...character, profileImageUrl: 'https://images.example.test/replacement.png' };
  assert.equal(find(render(CharacterImage, props), 'RemoteImage').props.source.uri, props.character.profileImageUrl);
});

test('Context creates settings for new IDs and ignores an older response after refresh', async () => {
  const { React, render } = hooks();
  const pending = [];
  const provider = load('src/state/AppContext.tsx', {
    './useChatPreferences': { useChatPreferences: () => ({ preferences: { textSize: '보통', enterToSend: false }, ready: true, updatePreferences() {} }) },
    react: React,
    '../services/authService': { authService: {} },
    '../services/characterService': { characterService: { getCharacters: () => new Promise((resolve) => pending.push(resolve)) } },
    '../services/profileService': { profileService: {} },
    '../types/user': { EMPTY_USER_PROFILE: {} },
    '../services/apiConfig': { API_CONFIG: {}, subscribeSession: () => () => {}, getSessionVersion: () => 0 },
    '../services/chatService': { chatService: {} },
    '../services/pushService': { pushService: { register: async () => {}, unregister: async () => {} } },
    '@react-native-async-storage/async-storage': {}, 'expo-file-system': {}, '../theme/colors': { colors },
  }).AppProvider;
  const value = () => render(provider, {}).props.value;
  const first = value().refreshCharacters();
  const second = value().refreshCharacters();
  pending[1]([character]);
  await second;
  pending[0]([{ ...character, id: 'stale-id' }]);
  await first;
  assert.deepEqual(value().characters.map(({ id }) => id), [character.id]);
  assert.equal(value().chatRoomSettings[character.id].roomName, `${character.name}와의 대화방`);
  assert.equal(value().charactersLoading, false);
  assert.equal(value().charactersError, false);
});

test('Context keeps hidden characters from chat sessions, prefers them over a stale list and drops them when unhidden', async () => {
  const { React, render } = hooks();
  let list = [character];
  const provider = load('src/state/AppContext.tsx', {
    './useChatPreferences': { useChatPreferences: () => ({ preferences: { textSize: '보통', enterToSend: false }, ready: true, updatePreferences() {} }) },
    react: React,
    '../services/authService': { authService: {} },
    '../services/characterService': { characterService: { getCharacters: async () => list } },
    '../services/profileService': { profileService: {} },
    '../types/user': { EMPTY_USER_PROFILE: {} },
    '../services/apiConfig': { API_CONFIG: {}, subscribeSession: () => () => {}, getSessionVersion: () => 0 },
    '../services/chatService': { chatService: {} },
    '../services/pushService': { pushService: { register: async () => {}, unregister: async () => {} } },
    '@react-native-async-storage/async-storage': {}, 'expo-file-system': {}, '../theme/colors': { colors },
  }).AppProvider;
  const value = () => render(provider, {}).props.value;
  const session = (extra) => ({ characterId: '77', characterName: '루미', characterProfileImageUrl: 'https://images.example.test/lumi.png',
    characterHidden: true, unreadCount: 2, updatedAt: '2026-11-16T10:00:00+09:00', ...extra });
  await value().refreshCharacters();

  value().applyChatSessions([session(), { ...session({ characterId: character.id, characterHidden: false }) }], true);
  const hidden = value().findCharacter('77');
  assert.deepEqual([hidden.hidden, hidden.name, hidden.profileImageUrl, hidden.unreadCount, hidden.bgmAvailable],
    [true, '루미', 'https://images.example.test/lumi.png', 2, false]);
  assert.equal(value().findCharacter(character.id), value().characters[0]);
  assert.equal(value().findCharacter('999'), undefined);
  assert.equal(value().chatRoomSettings['77'].roomName, '루미와의 대화방');
  // 이름이 없는 응답도 화면이 그릴 수 있는 이름을 쓴다
  value().applyChatSessions([session({ characterName: null })], false);
  assert.equal(value().findCharacter('77').name, '대화할 수 없는 캐릭터');

  // 기기에서 바꾼 방 이름은 캐릭터 목록을 다시 받아도 남는다. 숨기기 전에 받은 목록에 있어도 숨김 쪽을 쓴다
  value().updateChatRoomSettings('77', { roomName: '우리 방' });
  list = [character, { ...character, id: '77', name: '루미' }];
  await value().refreshCharacters();
  assert.equal(value().chatRoomSettings['77'].roomName, '우리 방');
  assert.equal(value().findCharacter('77').hidden, true);

  // 대화방 열기 응답이 숨김 해제를 알려 주면 그 캐릭터만 빠진다. 대화 목록 전체가 오면 목록에 없는 숨김도 빠진다
  value().applyChatSessions([session({ characterId: '78', characterName: '코코' })], false);
  value().applyChatSessions([session({ characterHidden: false })], false);
  assert.deepEqual(value().hiddenCharacters.map(({ id }) => id), ['78']);
  assert.equal(value().findCharacter('77').hidden, undefined);
  value().applyChatSessions([], true);
  assert.deepEqual(value().hiddenCharacters, []);
});

test('numeric server IDs retain local introduction content through the character code', () => {
  const { React, render } = hooks();
  const localIntro = { headline: '유지할 소개 제목', tags: [], details: [], sections: [
    { id: 'intro', title: '소개', paragraphs: ['기존 상세 소개 본문'], facts: [] },
  ] };
  const screen = load('src/screens/characters/CharacterChannelScreen.tsx', {
    react: React,
    'expo-image': expoImage,
    'react-native-safe-area-context': { SafeAreaView: 'SafeAreaView' },
    '../../state/useAuthImageSource': authImageHook().module,
    '../../services/characterService': { characterService: {} },
    'react-native': { ...native, Image: { resolveAssetSource: () => ({ width: 300, height: 400 }) },
      useWindowDimensions: () => ({ width: 400, fontScale: 1 }) },
    'lucide-react-native': { Megaphone: 'Megaphone' },
    'react-native-svg': { default: 'Svg', Defs: 'Defs', LinearGradient: 'LinearGradient', Rect: 'Rect', Stop: 'Stop' },
    '../../components/common/AppText': { Text: 'Text' },
    '../../components/common/CharacterImage': { CharacterImage: 'CharacterImage' },
    '../../components/common/Icon': { Icon: 'Icon' },
    '../../navigation/NavigationContext': { useNavigation: () => ({}), useRoute: () => ({ params: { characterId: '42' } }) },
    '../../state/AppContext': { useApp: () => ({ findCharacter: id => (id === '42' ? { ...character, id: '42', code: 'external-code' } : undefined) }) },
    '../../state/noticeStore': { showNotice() {} },
    '../../utils/characterAvailability': { CHARACTER_UNAVAILABLE_NOTICE: '지금은 볼 수 없는 캐릭터예요', isCharacterUnavailable: () => false },
    '../../content/groupChannels': createServices().load('src/content/groupChannels.ts'),
    '../../theme/colors': { colors },
    '../../mocks/characterIntroductions': { MOCK_CHARACTER_INTRODUCTIONS: { 'external-code': localIntro } },
  }).CharacterChannelScreen;
  const tree = render(screen, {});
  assert.ok(JSON.stringify(tree).includes(localIntro.headline));
  assert.ok(JSON.stringify(tree).includes('기존 상세 소개 본문'));
  assert.equal(find(tree, 'CharacterImage').props.character.id, '42');
});

function channelHarness(getCharacterById) {
  const h = hooks({ effects: true });
  const state = { characterId: '42', characters: [{ ...character, id: '42', code: 'external-code' }], appliedDetails: [],
    notices: [], wentBack: 0, refreshed: 0 };
  // 숨김 안내 판단(404)이 같은 ApiError를 쓰도록 한 harness에서 함께 불러온다
  const availability = createServices();
  state.ApiError = availability.load('src/services/apiClient.ts').ApiError;
  let token = 'first-token';
  const sourceCache = new Map();
  const useAuthImageSource = (uri) => {
    if (!uri) return undefined;
    const key = `${uri}:${token}`;
    if (!sourceCache.has(key)) sourceCache.set(key, { uri, headers: { Authorization: `Bearer ${token}` } });
    return sourceCache.get(key);
  };
  const NativeImage = Object.assign(() => null, { resolveAssetSource: source => typeof source === 'number' ? { width: 300, height: 400 } : source });
  const screen = load('src/screens/characters/CharacterChannelScreen.tsx', {
    react: h.React,
    'react-native': { ...native, Image: NativeImage, ScrollView: 'ScrollView', TouchableOpacity: 'Button', Modal: 'Modal', FlatList: 'FlatList',
      useWindowDimensions: () => ({ width: 400, fontScale: 1 }) },
    'expo-image': expoImage,
    'react-native-safe-area-context': { SafeAreaView: 'SafeAreaView' },
    'lucide-react-native': { Megaphone: 'Megaphone' },
    'react-native-svg': { default: 'Svg', Defs: 'Defs', LinearGradient: 'LinearGradient', Rect: 'Rect', Stop: 'Stop' },
    '../../components/common/AppText': { Text: 'Text' },
    '../../components/common/CharacterImage': { CharacterImage: 'CharacterImage' },
    '../../components/common/Icon': { Icon: 'Icon' },
    '../../navigation/NavigationContext': { useNavigation: () => ({ goBack: () => { state.wentBack++; } }),
      useRoute: () => ({ params: { characterId: state.characterId } }) },
    '../../state/AppContext': { useApp: () => ({ findCharacter: id => state.characters.find(c => c.id === id),
      applyCharacterDetail: detail => state.appliedDetails.push(detail),
      refreshCharactersSilently: async () => { state.refreshed++; } }) },
    '../../state/noticeStore': { showNotice: message => state.notices.push(message) },
    '../../utils/characterAvailability': availability.load('src/utils/characterAvailability.ts'),
    '../../content/groupChannels': availability.load('src/content/groupChannels.ts'),
    '../../state/useAuthImageSource': { useAuthImageSource },
    '../../services/characterService': { characterService: { getCharacterById } },
    '../../theme/colors': { colors },
    '../../mocks/characterIntroductions': { MOCK_CHARACTER_INTRODUCTIONS: {} },
  }).CharacterChannelScreen;
  const render = () => h.render(screen, {});
  const gallery = tree => findAll(tree, 'View').find(node => Array.isArray(node.props.style)
    && node.props.style.some(style => style?.aspectRatio));
  const main = tree => {
    const content = gallery(tree).children[0];
    return content.type === 'CharacterImage' ? content : content.children[0];
  };
  return { ...h, state, render, renderChild: h.render, gallery, main, setToken: value => { token = value; } };
}

const galleryImages = [
  { id: '101', imageUrl: 'https://api.example.test/api/images/characters/42/a.webp', sortOrder: 0, width: 600, height: 800 },
  { id: '102', imageUrl: 'https://api.example.test/api/images/characters/42/b.webp', sortOrder: 1, width: 800, height: 600 },
];
const settle = () => new Promise(resolve => setImmediate(resolve));

test('channel shows the official channel button only for a group that has an in-app channel screen', () => {
  const officialButton = tree => findAll(tree, 'Button').find(node => node.props.accessibilityLabel === '공식 채널 열기');
  for (const [groupCode, shown] of [['peachgirls', true], ['other-ip', false], [undefined, true]]) {
    const h = channelHarness(() => new Promise(() => {}));
    h.state.characters = [{ ...character, id: '42', code: 'external-code', groupCode }];
    assert.equal(Boolean(officialButton(h.render())), shown, `groupCode ${groupCode}`);
  }
});

test('channel leaves with a notice when the detail is 404 (hidden meanwhile) and hides a known hidden character', async () => {
  let h;
  h = channelHarness(async () => { throw new h.state.ApiError('CHARACTER_NOT_FOUND', '없음', 404); });
  h.render();
  h.flushEffects();
  await settle();
  assert.deepEqual([h.state.notices, h.state.wentBack, h.state.refreshed], [['지금은 볼 수 없는 캐릭터예요'], 1, 1]);
  // 다른 오류는 예전처럼 화면 안에서 알린다
  h = channelHarness(async () => { throw new h.state.ApiError('NETWORK_ERROR', '연결 실패'); });
  h.state.characters = [];
  h.render();
  h.flushEffects();
  await settle();
  assert.equal(h.state.wentBack, 0);
  assert.ok(JSON.stringify(h.render()).includes('캐릭터 정보를 불러오지 못했습니다.'));
  // 숨긴 캐릭터로 알려진 캐릭터는 상세를 받기 전에도 소개를 그리지 않는다
  h = channelHarness(() => new Promise(() => {}));
  h.state.characters = [{ ...character, id: '42', hidden: true }];
  assert.ok(JSON.stringify(h.render()).includes('캐릭터 정보를 불러오는 중입니다.'));
});

test('channel fetches its detail, prioritizes server photos and switches the main photo from a thumbnail', async () => {
  const calls = [];
  const h = channelHarness(async id => { calls.push(id); return { ...character, id, galleryImages }; });
  h.render();
  h.flushEffects();
  await settle();
  let tree = h.render();
  assert.deepEqual(calls, ['42']);
  assert.deepEqual(h.state.appliedDetails.map(detail => detail.id), ['42']);
  assert.equal(findAll(tree, 'Text').some(node => node.props.accessibilityRole === 'alert'), false);
  assert.equal(h.main(tree).props.photo.source.uri, galleryImages[0].imageUrl);
  assert.equal(h.gallery(tree).props.style[1].aspectRatio, 3 / 4);
  const thumbnails = findAll(tree, 'Button').filter(node => node.props.accessibilityLabel?.endsWith('사진 보기'));
  assert.equal(thumbnails.length, 2);
  assert.deepEqual(thumbnails.map(node => node.props.accessibilityLabel), ['New character 1번 사진 보기', 'New character 2번 사진 보기']);
  thumbnails[1].props.onPress();
  tree = h.render();
  assert.equal(h.main(tree).props.photo.source.uri, galleryImages[1].imageUrl);
  assert.equal(h.gallery(tree).props.style[1].aspectRatio, 3 / 4);
  h.flushEffects();
  assert.deepEqual(calls, ['42']);
});

test('detail responses for an older character and an unmounted screen cannot replace current data', async () => {
  const pending = [];
  const h = channelHarness(id => new Promise(resolve => pending.push({ id, resolve })));
  h.state.characters.push({ ...character, id: '43', profileImageUrl: 'https://images.example.test/43.png' });
  h.render();
  h.flushEffects();
  h.state.characterId = '43';
  h.render();
  h.flushEffects();
  pending[1].resolve({ ...character, id: '43', galleryImages: [{ ...galleryImages[1], id: 'latest-photo' }] });
  await settle();
  pending[0].resolve({ ...character, id: '42', galleryImages: [galleryImages[0]] });
  await settle();
  assert.equal(h.main(h.render()).props.photo.id, 'latest-photo');
  h.state.characterId = '42';
  h.render();
  h.flushEffects();
  h.unmount();
  pending[2].resolve({ ...character, id: '42', galleryImages });
  await settle();
  assert.equal(h.main(h.render()).props.character.profileImageUrl, character.profileImageUrl);
  assert.deepEqual(h.state.appliedDetails.map(detail => detail.id), ['43']);
});

test('missing server gallery uses the character image fallback without inventing gallery photos and reports detail failures', async () => {
  const h = channelHarness(async id => ({ ...character, id, profileImageUrl: null, galleryImages: [] }));
  assert.equal(h.main(h.render()).type, 'CharacterImage');
  assert.equal(h.main(h.render()).props.character.profileImageUrl, character.profileImageUrl);
  h.flushEffects();
  await settle();
  assert.equal(h.main(h.render()).props.character.profileImageUrl, null);
  assert.equal(findAll(h.render(), 'Button').filter(node => node.props.accessibilityLabel?.endsWith('사진 보기')).length, 0);
  assert.equal(findAll(h.render(), 'Text').some(node => node.props.accessibilityRole === 'alert'), false);
  const failed = channelHarness(async () => { throw new Error('Unavailable'); });
  failed.render();
  failed.flushEffects();
  await settle();
  assert.ok(JSON.stringify(failed.render()).includes('사진 정보를 불러오지 못했습니다.'));
  assert.equal(failed.main(failed.render()).props.character.profileImageUrl, character.profileImageUrl);
});

test('gallery photos use expo-image with authentication and retry after token or URL changes', () => {
  const h = channelHarness(async () => null);
  h.state.characters[0].galleryImages = galleryImages;
  const main = h.main(h.render());
  h.reset();
  // The gallery component keeps its own hook state, separate from its parent screen.
  const renderImage = props => h.renderChild(main.type, props);
  let tree = renderImage(main.props);
  assert.equal(tree.type, 'RemoteImage');
  assert.equal(tree.props.source.headers.Authorization, 'Bearer first-token');
  tree.props.onError();
  assert.equal(renderImage(main.props).type, 'CharacterImage');
  h.setToken('second-token');
  tree = renderImage(main.props);
  assert.equal(tree.type, 'RemoteImage');
  assert.equal(tree.props.source.headers.Authorization, 'Bearer second-token');
  tree.props.onError();
  const changed = { ...main.props, photo: { ...main.props.photo, source: { uri: galleryImages[1].imageUrl } } };
  assert.equal(renderImage(changed).props.source.uri, galleryImages[1].imageUrl);
});

test('all preview photos keep the same height and opening, selecting and closing the viewer stays in sync', () => {
  const h = channelHarness(async () => null);
  const third = { ...galleryImages[0], id: '103', width: 1000, height: 1000 };
  h.state.characters[0].galleryImages = [...galleryImages, third];
  const viewer = tree => tree.children.find(node => node?.type?.name === 'GalleryViewer');
  assert.equal(viewer(h.render()), undefined);
  for (let index = 0; index < 3; index++) {
    let tree = h.render();
    const thumbnails = findAll(tree, 'Button').filter(node => node.props.accessibilityLabel?.endsWith('사진 보기'));
    thumbnails[index].props.onPress();
    tree = h.render();
    assert.equal(h.gallery(tree).props.style[1].aspectRatio, 3 / 4);
    assert.equal(h.main(tree).props.contentFit, 'cover');
  }
  h.gallery(h.render()).children[0].props.onPress();
  let opened = viewer(h.render());
  assert.equal(opened.props.selectedPhotoId, third.id);
  assert.equal(opened.props.photos.length, 3);
  opened.props.onSelect(galleryImages[0].id);
  assert.equal(h.main(h.render()).props.photo.id, galleryImages[0].id);
  opened = viewer(h.render());
  opened.props.onClose();
  assert.equal(viewer(h.render()), undefined);
});

test('fullscreen viewer uses the page background, fits entire images, swipes and jumps from thumbnails', () => {
  const h = channelHarness(async () => null);
  h.state.characters[0].galleryImages = galleryImages;
  h.gallery(h.render()).children[0].props.onPress();
  const viewer = h.render().children.find(node => node?.type?.name === 'GalleryViewer');
  const selections = [], offsets = [];
  let closed = 0;
  const props = { ...viewer.props, selectedPhotoId: galleryImages[1].id,
    onSelect: id => selections.push(id), onClose: () => { closed++; } };
  h.reset();
  const tree = h.renderChild(viewer.type, props);
  assert.equal(find(tree, 'SafeAreaView').props.style.backgroundColor, colors.background);
  const modal = find(tree, 'Modal');
  assert.equal(modal.props.presentationStyle, 'fullScreen');
  modal.props.onRequestClose();
  findAll(tree, 'Button').find(node => node.props.accessibilityLabel === '전체화면 사진 닫기').props.onPress();
  assert.equal(closed, 2);
  const pages = find(tree, 'FlatList');
  assert.equal(pages.props.horizontal, true);
  assert.equal(pages.props.pagingEnabled, true);
  assert.equal(pages.props.initialScrollIndex, 1);
  assert.deepEqual(pages.props.getItemLayout(null, 1), { length: 400, offset: 400, index: 1 });
  const page = pages.props.renderItem({ item: pages.props.data[0], index: 0 });
  assert.equal(page.children[0].props.contentFit, 'contain');
  assert.equal(page.children[0].props.accessibilityLabel, 'New character 1번 전체 사진');
  pages.props.onMomentumScrollEnd({ nativeEvent: { contentOffset: { x: 0 } } });
  pages.props.onMomentumScrollEnd({ nativeEvent: { contentOffset: { x: 400 } } });
  assert.deepEqual(selections, galleryImages.map(photo => photo.id));
  pages.props.ref.current = { scrollToOffset: options => offsets.push(options) };
  const thumbnails = findAll(tree, 'Button').filter(node => node.props.accessibilityLabel?.endsWith('전체 사진 보기'));
  assert.deepEqual(thumbnails.map(node => node.props.accessibilityState.selected), [false, true]);
  thumbnails[0].props.onPress();
  assert.deepEqual(offsets, [{ offset: 0, animated: true }]);
  assert.equal(selections.at(-1), galleryImages[0].id);
});
