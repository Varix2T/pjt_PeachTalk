const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const test = require('node:test');
const ts = require('typescript');
const { createServices } = require('./helpers/loadServices.cjs');

function load(relative, imports) {
  const source = fs.readFileSync(path.join(__dirname, '..', relative), 'utf8');
  const code = ts.transpileModule(source, { compilerOptions: {
    module: ts.ModuleKind.CommonJS, jsx: ts.JsxEmit.React, esModuleInterop: true,
  } }).outputText;
  const module = { exports: {} };
  new Function('require', 'module', 'exports', code)(name => {
    assert.ok(Object.hasOwn(imports, name), name);
    return imports[name];
  }, module, module.exports);
  return module.exports;
}

function preferences(memberId = 'a', stored = new Map(), storageOverrides = {}) {
  const slots = [], notices = [], writes = [];
  let index = 0, effects = [];
  const React = {
    useState(initial) {
      const position = index++;
      if (!(position in slots)) slots[position] = initial;
      return [slots[position], value => { slots[position] = value; }];
    },
    useRef(initial) {
      const position = index++;
      if (!(position in slots)) slots[position] = { current: initial };
      return slots[position];
    },
    useEffect(callback, dependencies) {
      const position = index++;
      const previous = slots[position];
      if (!previous || dependencies.some((value, i) => value !== previous.dependencies[i])) {
        effects.push(() => {
          previous?.cleanup?.();
          slots[position] = { dependencies, cleanup: callback() };
        });
      }
    },
  };
  const storage = {
    getItem: async key => stored.get(key) ?? null,
    setItem: async (key, value) => { writes.push({ key, value }); stored.set(key, value); },
    ...storageOverrides,
  };
  const { useChatPreferences } = load('src/state/useChatPreferences.ts', {
    react: React,
    '@react-native-async-storage/async-storage': storage,
    '../types/chatPreferences': createServices().load('src/types/chatPreferences.ts'),
    './noticeStore': { showNotice: (...args) => notices.push(args) },
  });
  const render = (nextMemberId = memberId) => {
    memberId = nextMemberId;
    index = 0;
    effects = [];
    const result = useChatPreferences(memberId);
    effects.forEach(callback => callback());
    return result;
  };
  return { render, stored, writes, notices };
}

const settle = () => new Promise(resolve => setImmediate(resolve));
const defaults = { textSize: '보통', enterToSend: false };

test('preferences restore per account and survive remounting', async () => {
  const screen = preferences();
  assert.equal(screen.render().ready, false);
  await settle();
  const ready = screen.render();
  assert.deepEqual(ready.preferences, defaults);
  ready.updatePreferences({ textSize: '크게' });
  ready.updatePreferences({ enterToSend: true });
  assert.deepEqual(screen.render().preferences, { textSize: '크게', enterToSend: true });
  await settle();
  const restored = preferences('a', screen.stored);
  restored.render();
  await settle();
  assert.deepEqual(restored.render().preferences, { textSize: '크게', enterToSend: true });
  const anotherAccount = preferences('b', screen.stored);
  anotherAccount.render();
  await settle();
  assert.deepEqual(anotherAccount.render().preferences, defaults);
});

test('missing, malformed and unsupported saved preferences fall back safely', async () => {
  for (const raw of ['invalid json', 'null', '[]', '42', '{"textSize":"unknown","enterToSend":"true"}']) {
    const screen = preferences('a', new Map([['chat-preferences-a', raw]]));
    screen.render();
    await settle();
    assert.deepEqual(screen.render().preferences, defaults);
    assert.equal(screen.render().ready, true);
  }
  const partial = preferences('a', new Map([['chat-preferences-a', '{"enterToSend":true}']]));
  partial.render();
  await settle();
  assert.deepEqual(partial.render().preferences, { textSize: '보통', enterToSend: true });
});

test('account changes ignore late loads and clear the previous account immediately', async () => {
  const reads = new Map();
  const screen = preferences('a', new Map(), { getItem: key => new Promise(resolve => reads.set(key, resolve)) });
  screen.render();
  await settle();
  const switched = screen.render('b');
  assert.deepEqual(switched.preferences, defaults);
  assert.equal(switched.ready, false);
  await settle();
  reads.get('chat-preferences-b')('{"textSize":"작게","enterToSend":false}');
  await settle();
  reads.get('chat-preferences-a')('{"textSize":"크게","enterToSend":true}');
  await settle();
  assert.deepEqual(screen.render().preferences, { textSize: '작게', enterToSend: false });
  assert.deepEqual(screen.render('').preferences, defaults);
});

test('settings cannot overwrite saved preferences before restoration completes', async () => {
  let finish;
  const screen = preferences('a', new Map(), { getItem: () => new Promise(resolve => { finish = resolve; }) });
  const initial = screen.render();
  await settle();
  initial.updatePreferences({ enterToSend: true });
  assert.equal(screen.writes.length, 0);
  finish('{"textSize":"크게","enterToSend":false}');
  await settle();
  assert.deepEqual(screen.render().preferences, { textSize: '크게', enterToSend: false });
});

test('rapid preference changes are written in order and storage failure permits retry', async () => {
  const pending = [], values = [];
  const screen = preferences('a', new Map(), { setItem: (key, value) => {
    values.push(JSON.parse(value));
    return new Promise((resolve, reject) => pending.push({ resolve, reject }));
  } });
  screen.render();
  await settle();
  const ready = screen.render();
  ready.updatePreferences({ textSize: '크게' });
  ready.updatePreferences({ enterToSend: true });
  await settle();
  assert.equal(values.length, 1);
  pending[0].reject(new Error('storage unavailable'));
  await settle();
  assert.equal(screen.notices.length, 1);
  assert.equal(values.length, 2);
  pending[1].resolve();
  await settle();
  assert.deepEqual(values[1], { textSize: '크게', enterToSend: true });
});

test('signing back into an account waits for its pending preference write', async () => {
  const stored = new Map();
  let finish;
  const screen = preferences('a', stored, { setItem: (key, value) => new Promise(resolve => {
    finish = () => { stored.set(key, value); resolve(); };
  }) });
  screen.render();
  await settle();
  screen.render().updatePreferences({ textSize: '크게' });
  await settle();
  screen.render('');
  screen.render('a');
  await settle();
  assert.equal(screen.render().ready, false);
  finish();
  await settle();
  assert.deepEqual(screen.render().preferences, { textSize: '크게', enterToSend: false });
});

test('chat settings controls update shared preferences and are absent from environment settings', () => {
  const React = require('react');
  const services = createServices();
  const patches = [];
  const shared = { textSize: '보통', enterToSend: false };
  let ready = true;
  let routeCharacterId = '42';
  let notificationState = { ready: true, loading: false, settings: { pushEnabled: true, proactiveEnabled: true } };
  const notificationPatches = [];
  let notificationRetries = 0;
  let previousNotifications;
  const imports = {
    react: { ...React, useState: initial => [initial, () => {}], useRef: initial => ({ current: initial }), useEffect() {} },
    'react-native': { View: 'View', ScrollView: 'ScrollView', TextInput: 'Input', TouchableOpacity: 'Button',
      Modal: 'Modal', Pressable: 'Pressable', Keyboard: { dismiss() {} }, StyleSheet: { create: styles => styles } },
    'react-native-safe-area-context': { useSafeAreaInsets: () => ({ top: 24, bottom: 0 }) },
    '../../state/AppContext': { useApp: () => ({ logout() {}, user: { id: '7' }, chatPreferences: shared, chatPreferencesReady: ready,
      characters: [{ id: '42', name: '코미' }], findCharacter: id => (id === '42' ? { id: '42', name: '코미' } : undefined),
      chatRoomSettings: { '42': { roomName: '코미와의 대화방' } },
      updateChatRoomSettings() {}, leaveChatRoom() {},
      updateChatPreferences: patch => { patches.push(patch); Object.assign(shared, patch); } }) },
    '../../navigation/NavigationContext': { useNavigation: () => ({ goBack() {}, navigate() {} }),
      useRoute: () => ({ params: { characterId: routeCharacterId } }) },
    'expo-image-picker': {}, 'expo-file-system': {},
    '../../components/common/FeedbackStates': { ErrorState: 'ErrorState' },
    '../../components/chat/BackgroundColorPicker': { BackgroundColorPicker: 'BackgroundColorPicker' },
    '../../services/authService': { authService: {} },
    '../../services/apiConfig': { REGISTRATION_TERMS: [] },
    '../../state/useNotificationSettings': { useNotificationSettings: () => ({ ...notificationState, paused: notificationState.paused ?? false,
      updateSettings: patch => { notificationPatches.push(patch); Object.assign(notificationState.settings, patch); },
      setPaused: paused => {
        if (paused) previousNotifications = { ...notificationState.settings };
        const patch = paused ? { pushEnabled: false, proactiveEnabled: false } : previousNotifications;
        notificationPatches.push(patch);
        Object.assign(notificationState.settings, patch);
        notificationState.paused = paused;
      },
      retry: () => { notificationRetries++; },
    }) },
    '../../utils/appVersion': { getAppVersion: () => '1.9.0' },
    '../../state/noticeStore': { showNotice() {} },
  };
  for (const theme of ['colors', 'spacing', 'typography']) imports[`../../theme/${theme}`] = services.load(`src/theme/${theme}.ts`);
  for (const component of ['AppHeader', 'SettingsRow', 'SectionCard', 'ConfirmDialog', 'KeyboardScreen', 'PrimaryButton', 'Icon']) {
    imports[`../../components/common/${component}`] = { [component]: component };
  }
  imports['../../components/common/AppText'] = { Text: 'Text' };
  const { SettingsScreen } = load('src/screens/settings/SettingsScreen.tsx', imports);
  const { ChatRoomSettingsScreen } = load('src/screens/chat/ChatRoomSettingsScreen.tsx', imports);
  function nodes(node) {
    if (!React.isValidElement(node)) return [];
    return [node, ...React.Children.toArray(node.props.children).flatMap(nodes)];
  }
  const setting = label => nodes(ChatRoomSettingsScreen()).find(node => node.props.label === label);
  const pauseSetting = () => nodes(SettingsScreen()).find(node => node.props.label === '알림 일시정지 설정');
  notificationState = { ready: false, loading: true, settings: null };
  assert.equal(pauseSetting().props.switchLoading, true);
  assert.equal(pauseSetting().props.subLabel, undefined);
  assert.equal(pauseSetting().props.disabled, true);
  notificationState = { ready: true, loading: false, settings: { pushEnabled: false, proactiveEnabled: true } };
  assert.equal(pauseSetting().props.switchLoading, false);
  assert.equal(pauseSetting().props.switchValue, false);
  assert.equal(pauseSetting().props.subLabel, undefined);
  const environmentSetting = label => nodes(SettingsScreen()).find(node => node.props.label === label);
  assert.equal(environmentSetting('채팅 알림 설정'), undefined);
  for (const label of ['알림 일시정지 설정', '새 메시지 수신 알림', '캐릭터 선제 발화 알림']) {
    assert.equal(environmentSetting(label).props.hasSwitch, true);
    assert.equal(environmentSetting(label).props.disabled, false);
    assert.deepEqual(environmentSetting(label).props.style, environmentSetting('프로필 수정').props.style);
    assert.equal(environmentSetting(label).props.style.minHeight, 52);
  }
  assert.equal(environmentSetting('새 메시지 수신 알림').props.switchValue, false);
  assert.equal(environmentSetting('캐릭터 선제 발화 알림').props.switchValue, true);
  environmentSetting('새 메시지 수신 알림').props.onSwitchChange(true);
  assert.equal(environmentSetting('새 메시지 수신 알림').props.switchValue, true);
  environmentSetting('새 메시지 수신 알림').props.onSwitchChange(false);
  assert.equal(pauseSetting().props.switchValue, false);
  environmentSetting('캐릭터 선제 발화 알림').props.onSwitchChange(false);
  assert.deepEqual(notificationPatches, [{ pushEnabled: true }, { pushEnabled: false }, { proactiveEnabled: false }]);
  notificationState.settings = { pushEnabled: true, proactiveEnabled: true };
  pauseSetting().props.onSwitchChange(true);
  assert.deepEqual(notificationPatches.at(-1), { pushEnabled: false, proactiveEnabled: false });
  assert.equal(pauseSetting().props.switchValue, true);
  assert.equal(environmentSetting('새 메시지 수신 알림').props.disabled, true);
  assert.equal(environmentSetting('캐릭터 선제 발화 알림').props.disabled, true);
  assert.equal(environmentSetting('새 메시지 수신 알림').props.switchValue, false);
  assert.equal(environmentSetting('캐릭터 선제 발화 알림').props.switchValue, false);
  pauseSetting().props.onSwitchChange(false);
  assert.deepEqual(notificationPatches.at(-1), { pushEnabled: true, proactiveEnabled: true });
  assert.equal(environmentSetting('캐릭터 선제 발화 알림').props.switchValue, true);
  const notificationSection = nodes(SettingsScreen()).find(node => node.type === 'SectionCard' && node.props.title === '알림');
  const notificationRows = React.Children.toArray(notificationSection.props.children).filter(node => node.type === 'SettingsRow');
  assert.deepEqual(notificationRows.map(node => node.props.label), [
    '야간 에티켓 시간 (23:00 ~ 08:00)', '알림 일시정지 설정', '새 메시지 수신 알림', '캐릭터 선제 발화 알림',
  ]);
  const night = environmentSetting('야간 에티켓 시간 (23:00 ~ 08:00)');
  assert.equal(night.props.showChevron, false);
  assert.equal(night.props.hasSwitch, undefined);
  assert.equal(night.props.subLabel, undefined);
  notificationState = { ...notificationState, error: '설정 조회 오류', ready: false };
  const retry = nodes(SettingsScreen()).find(node => node.props.title === '다시 불러오기');
  assert.ok(retry);
  retry.props.onPress();
  assert.equal(notificationRetries, 1);
  assert.equal(environmentSetting('새 메시지 수신 알림').props.disabled, true);
  notificationState = { ...notificationState, error: undefined, ready: true };
  const fontSize = imports['../../theme/typography'].fontSize;
  for (const section of nodes(ChatRoomSettingsScreen()).filter(node => node.type === 'SectionCard')) {
    assert.equal(section.props.titleStyle.fontSize, fontSize.sm);
  }
  for (const label of ['글자 크기', 'Enter 키로 줄바꿈', '배경 설정', '채팅방 나가기']) {
    assert.equal(setting(label).props.labelStyle.fontSize, fontSize.base);
  }
  for (const label of ['글자 크기', '배경 설정']) {
    assert.equal(setting(label).props.valueTextStyle.fontSize, fontSize.sm);
  }
  const nameInput = nodes(ChatRoomSettingsScreen()).find(node => node.props.accessibilityLabel === '채팅방 이름 입력');
  assert.equal(nameInput.props.style.fontSize, fontSize.base);
  assert.equal(nodes(SettingsScreen()).some(node => node.props.title === '채팅 화면'), false);
  assert.equal(nodes(SettingsScreen()).some(node => node.props.label === '글자 크기'), false);
  assert.equal(nodes(SettingsScreen()).some(node => node.props.label === 'Enter 키로 전송'), false);
  for (const expected of ['크게', '작게', '보통']) {
    setting('글자 크기').props.onPress();
    assert.equal(setting('글자 크기').props.valueText, expected);
  }
  assert.equal(setting('Enter 키로 줄바꿈').props.subLabel, undefined);
  assert.equal(setting('Enter 키로 줄바꿈').props.switchValue, false);
  setting('Enter 키로 줄바꿈').props.onSwitchChange(true);
  assert.equal(setting('Enter 키로 줄바꿈'), undefined);
  assert.equal(setting('Enter 키로 전송').props.subLabel, undefined);
  assert.equal(setting('Enter 키로 전송').props.switchValue, true);
  assert.deepEqual(patches.at(-1), { enterToSend: true });
  ready = false;
  assert.equal(setting('글자 크기').props.disabled, true);
  assert.equal(setting('Enter 키로 전송').props.disabled, true);
  assert.equal(nodes(SettingsScreen()).some(node => node.props.label === '배터리 사용량 최적화 제외'), false);
  assert.equal(nodes(SettingsScreen()).some(node => node.props.title === '메시지 수신 관리'), false);
  assert.equal(JSON.stringify(SettingsScreen()).includes('PeachTalk Mobile Framework'), false);
  // 모르는 캐릭터의 대화방 설정은 다른 캐릭터의 설정 대신 안내만 보여 준다 (405)
  routeCharacterId = '99';
  const missing = nodes(ChatRoomSettingsScreen());
  assert.equal(missing.find(node => node.type === 'ErrorState').props.message, '채팅방 설정을 열 수 없어요.');
  assert.equal(missing.some(node => node.props.label === '배경 설정'), false);
});
