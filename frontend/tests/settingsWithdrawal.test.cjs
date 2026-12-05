const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const test = require('node:test');
const ts = require('typescript');
const { createServices } = require('./helpers/loadServices.cjs');

function settingsWithdrawal() {
  const services = createServices();
  const slots = [];
  const requests = [];
  const timers = new Map();
  const cleanups = [];
  const focusEvents = [];
  let timerId = 0;
  let index = 0;
  let focusCount = 0;
  let dismissCount = 0;
  let withdraw = async () => {};
  const React = {
    createElement: (type, props, ...children) => ({ type, props: props || {}, children }),
    useState(initial) {
      const slot = index++;
      if (!Object.hasOwn(slots, slot)) slots[slot] = initial;
      return [slots[slot], value => { slots[slot] = value; }];
    },
    useRef(initial) {
      const slot = index++;
      if (!Object.hasOwn(slots, slot)) slots[slot] = { current: initial };
      return slots[slot];
    },
    useEffect(callback) {
      const slot = index++;
      if (!Object.hasOwn(slots, slot)) {
        slots[slot] = true;
        cleanups.push(callback());
      }
    },
  };
  const imports = {
    react: React,
    'react-native': { View: 'View', ScrollView: 'ScrollView', TextInput: 'Input', Modal: 'Modal', Pressable: 'Backdrop',
      Linking: {}, Keyboard: { dismiss() { dismissCount++; } }, StyleSheet: { create: value => value, absoluteFill: {} } },
    'react-native-safe-area-context': { useSafeAreaInsets: () => ({ top: 24, bottom: 16 }) },
    '../../state/AppContext': { useApp: () => ({ logout() {}, user: { id: '7' } }) },
    '../../navigation/NavigationContext': { useNavigation: () => ({ goBack() {}, navigate() {} }) },
    '../../services/authService': { authService: { withdraw: async request => { requests.push(request); await withdraw(); } } },
    '../../services/apiConfig': { REGISTRATION_TERMS: [] },
    '../../state/useNotificationSettings': { useNotificationSettings: () => ({ ready: true, settings: { pushEnabled: true } }) },
    '../../utils/appVersion': { getAppVersion: () => '1.9.0' },
    '../../state/noticeStore': { showNotice() {} },
    '../../components/common/AppText': { Text: 'Text' },
  };
  for (const component of ['AppHeader', 'SettingsRow', 'SectionCard', 'ConfirmDialog', 'KeyboardScreen', 'PrimaryButton']) {
    imports[`../../components/common/${component}`] = { [component]: component };
  }
  for (const theme of ['colors', 'spacing', 'typography']) imports[`../../theme/${theme}`] = services.load(`src/theme/${theme}.ts`);
  const source = fs.readFileSync(path.join(__dirname, '../src/screens/settings/SettingsScreen.tsx'), 'utf8');
  const code = ts.transpileModule(source, { compilerOptions: {
    module: ts.ModuleKind.CommonJS, jsx: ts.JsxEmit.React, esModuleInterop: true,
  } }).outputText;
  const module = { exports: {} };
  new Function('require', 'module', 'exports', 'setTimeout', 'clearTimeout', code)(name => {
    assert.ok(Object.hasOwn(imports, name), name);
    return imports[name];
  }, module, module.exports, (callback, delay) => {
    assert.equal(delay, 150);
    timers.set(++timerId, callback);
    return timerId;
  }, id => timers.delete(id));
  function render() {
    index = 0;
    return module.exports.SettingsScreen();
  }
  function nodes(node) {
    return node && typeof node === 'object' ? [node, ...node.children.flat(Infinity).flatMap(nodes)] : [];
  }
  const find = predicate => nodes(render()).find(predicate);
  const modal = () => find(node => node.type === 'Modal');
  const input = () => find(node => node.type === 'Input');
  const button = title => find(node => node.type === 'PrimaryButton' && node.props.title === title);
  const consent = () => find(node => node.props.label === '유료 구독 중 탈퇴에 동의합니다');
  function flushFocus() {
    for (const [id, callback] of timers) {
      timers.delete(id);
      callback();
    }
  }
  function open(runFocus = true) {
    find(node => node.type === 'SettingsRow' && node.props.label === '회원 탈퇴').props.onPress();
    input().props.ref.current = {
      blur() { focusEvents.push('blur'); },
      focus() { focusCount++; focusEvents.push('focus'); },
    };
    modal().props.onShow();
    if (runFocus) flushFocus();
  }
  return { render, nodes, find, modal, input, button, consent, open, requests,
    flushFocus, focusEvents, unmount: () => cleanups.forEach(cleanup => cleanup?.()),
    setWithdraw: callback => { withdraw = callback; }, focusCount: () => focusCount, dismissCount: () => dismissCount };
}

test('withdrawal opens as a full-width bottom sheet and focuses the password field', () => {
  const screen = settingsWithdrawal();
  assert.equal(screen.modal(), undefined);
  screen.open(false);
  const modal = screen.modal();
  assert.equal(modal.props.animationType, 'slide');
  assert.equal(modal.props.statusBarTranslucent, true);
  assert.equal(screen.focusCount(), 0);
  screen.flushFocus();
  assert.equal(screen.focusCount(), 1);
  assert.deepEqual(screen.focusEvents, ['blur', 'focus']);
  assert.equal(screen.input().props.showSoftInputOnFocus, true);
  assert.equal(screen.input().props.secureTextEntry, true);
  const keyboard = screen.find(node => node.type === 'KeyboardScreen');
  assert.equal(keyboard.props.keyboardVerticalOffset, 0);
  assert.equal(keyboard.props.style[0].justifyContent, 'flex-end');
  const sheet = screen.find(node => node.props.accessibilityViewIsModal);
  assert.equal(sheet.props.style[0].width, '100%');
  assert.equal(sheet.props.style[0].maxHeight, '100%');
  assert.equal(screen.consent().props.borderBottom, false);
  screen.input().props.onChangeText('temporary-password');
  screen.consent().props.onSwitchChange(true);
  screen.button('취소').props.onPress();
  assert.equal(screen.modal(), undefined);
  assert.equal(screen.dismissCount(), 1);
  screen.open();
  assert.equal(screen.input().props.value, '');
  assert.equal(screen.consent().props.switchValue, false);
  screen.modal().props.onShow();
  screen.button('취소').props.onPress();
  screen.flushFocus();
  assert.equal(screen.focusCount(), 2);
  screen.open(false);
  screen.unmount();
  screen.flushFocus();
  assert.equal(screen.focusCount(), 2);
});

test('withdrawal requires a password, prevents duplicate submission and closes after success', async () => {
  const screen = settingsWithdrawal();
  screen.open();
  await screen.button('탈퇴하기').props.onPress();
  assert.equal(screen.requests.length, 0);
  screen.flushFocus();
  assert.equal(screen.focusCount(), 2);
  let resolve;
  screen.setWithdraw(() => new Promise(done => { resolve = done; }));
  screen.input().props.onChangeText('temporary-password');
  screen.consent().props.onSwitchChange(true);
  const submit = screen.button('탈퇴하기').props.onPress;
  const pending = submit();
  await submit();
  assert.deepEqual(screen.requests, [{ password: 'temporary-password', confirmActiveSubscription: true }]);
  assert.equal(screen.input().props.editable, false);
  assert.equal(screen.consent().props.disabled, true);
  assert.equal(screen.button('취소').props.disabled, true);
  screen.modal().props.onRequestClose();
  assert.ok(screen.modal());
  resolve();
  await pending;
  assert.equal(screen.modal(), undefined);
  assert.equal(screen.dismissCount(), 1);
});

test('withdrawal failure keeps the sheet and password available for retry', async () => {
  const screen = settingsWithdrawal();
  screen.open();
  screen.input().props.onChangeText('temporary-password');
  screen.setWithdraw(async () => { throw new Error('비밀번호를 확인해주세요.'); });
  await screen.button('탈퇴하기').props.onPress();
  assert.ok(screen.modal());
  assert.equal(screen.input().props.value, 'temporary-password');
  assert.equal(screen.input().props.editable, true);
  assert.ok(screen.find(node => node.props.accessibilityRole === 'alert' && node.children.includes('비밀번호를 확인해주세요.')));
  screen.setWithdraw(async () => {});
  await screen.button('탈퇴하기').props.onPress();
  assert.equal(screen.requests.length, 2);
  assert.equal(screen.modal(), undefined);
});
