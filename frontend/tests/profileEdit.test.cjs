const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const test = require('node:test');
const ts = require('typescript');
const { createServices } = require('./helpers/loadServices.cjs');

function profileEditor() {
  const services = createServices();
  const slots = [];
  let index = 0;
  let effects = [];
  let guard;
  let pickedPhoto = null;
  let update = async () => {};
  let confirmationWasVisible = false;
  const confirmations = [], actions = [], updates = [], notices = [];
  const user = { name: '테스트유저', email: 'user@example.test', birthday: '2000-01-01' };
  const navigation = {
    goBack: () => attemptLeave({ type: 'GO_BACK' }),
    dispatch(action) {
      assert.equal(guard.enabled, false, 'navigation resumes after the removal guard is disabled');
      actions.push(action);
    },
  };
  const React = {
    createElement: (type, props, ...children) => ({ type, props: props || {}, children }),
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
      if (!slots[position] || dependencies.some((value, i) => value !== slots[position][i])) effects.push(callback);
      slots[position] = dependencies;
    },
  };
  const imports = {
    react: React,
    'expo-image': { Image: 'Image' },
    '../../state/useAuthImageSource': { useAuthImageSource: uri => uri ? { uri } : undefined },
    '@react-navigation/native': {
      useNavigation: () => navigation,
      usePreventRemove: (enabled, callback) => { guard = { enabled, callback }; },
      CommonActions: { goBack: () => ({ type: 'GO_BACK' }) },
    },
    'react-native': {
      Image: 'Image', ScrollView: 'ScrollView', TextInput: 'Input', TouchableOpacity: 'Button', View: 'View',
      Keyboard: { dismiss() {} },
      StyleSheet: { create: styles => styles, hairlineWidth: 0.5, absoluteFill: {} },
    },
    '../../state/AppContext': { useApp: () => ({ user, updateUserProfile: async patch => {
      updates.push(patch);
      await update(patch);
    } }) },
    '../../services/profileImageService': { pickProfileImage: async () => pickedPhoto },
    '../../services/apiClient': services.load('src/services/apiClient.ts'),
    '../../state/noticeStore': { showNotice: (...args) => notices.push(args) },
    '../../utils/authValidation': services.load('src/utils/authValidation.ts'),
  };
  for (const theme of ['colors', 'spacing', 'typography']) imports[`../../theme/${theme}`] = services.load(`src/theme/${theme}.ts`);
  for (const component of ['KeyboardScreen', 'AppHeader', 'Avatar', 'Icon', 'FieldError', 'ConfirmDialog']) {
    imports[`../../components/common/${component}`] = { [component]: component };
  }
  imports['../../components/common/AppText'] = { Text: 'Text' };
  const source = fs.readFileSync(path.join(__dirname, '../src/screens/profile/ProfileEditScreen.tsx'), 'utf8');
  const code = ts.transpileModule(source, { compilerOptions: {
    module: ts.ModuleKind.CommonJS, jsx: ts.JsxEmit.React, esModuleInterop: true,
  } }).outputText;
  const module = { exports: {} };
  new Function('require', 'module', 'exports', code)(name => {
    assert.ok(Object.hasOwn(imports, name), name);
    return imports[name];
  }, module, module.exports);
  function render() {
    index = 0;
    effects = [];
    const tree = module.exports.ProfileEditScreen();
    effects.forEach(callback => callback());
    const confirmation = nodes(tree).find(node => node.type === 'ConfirmDialog');
    if (confirmation.props.visible && !confirmationWasVisible) confirmations.push(confirmation.props);
    confirmationWasVisible = confirmation.props.visible;
    return tree;
  }
  function nodes(node) {
    if (!node || typeof node !== 'object') return [];
    return [node, ...node.children.flat(Infinity).flatMap(nodes)];
  }
  const find = predicate => nodes(render()).find(predicate);
  const field = label => find(node => node.props.accessibilityLabel === label);
  function attemptLeave(action = { type: 'GO_BACK' }) {
    render();
    if (guard.enabled) guard.callback({ data: { action } });
    else navigation.dispatch(action);
    render();
  }
  const dialog = () => find(node => node.type === 'ConfirmDialog');
  const choose = label => {
    const confirmation = dialog();
    if (label === confirmation.props.confirmText) confirmation.props.onConfirm();
    else {
      assert.equal(label, confirmation.props.cancelText);
      confirmation.props.onCancel();
    }
    render();
  };
  return { render, find, field, attemptLeave, choose, dialog, confirmations, actions, updates, notices, user,
    setPhoto: uri => { pickedPhoto = uri; }, setUpdate: callback => { update = callback; } };
}

const settle = () => new Promise(resolve => setImmediate(resolve));

test('unchanged and reverted profile edits leave without confirmation', () => {
  const screen = profileEditor();
  screen.attemptLeave();
  assert.equal(screen.confirmations.length, 0);
  screen.field('닉네임 입력').props.onChangeText('새닉네임');
  screen.field('닉네임 입력').props.onChangeText('테스트유저');
  screen.attemptLeave();
  assert.equal(screen.confirmations.length, 0);
  assert.equal(screen.actions.length, 2);
});

test('unsaved back navigation prompts once and can continue editing or discard', () => {
  const screen = profileEditor();
  screen.field('닉네임 입력').props.onChangeText('새닉네임');
  screen.find(node => node.type === 'AppHeader').props.onBack();
  screen.attemptLeave();
  assert.equal(screen.confirmations.length, 1);
  assert.equal(screen.confirmations[0].title, '편집 나가기');
  assert.equal(screen.dialog().props.dialogStyle.backgroundColor, '#FFFFFF');
  assert.equal(screen.dialog().props.textButtons, true);
  assert.equal(screen.dialog().props.confirmText, '확인');
  assert.equal(screen.dialog().props.cancelText, '취소');
  screen.choose('취소');
  assert.equal(screen.actions.length, 0);
  assert.equal(screen.field('닉네임 입력').props.value, '새닉네임');
  const action = { type: 'POP', payload: { count: 1 } };
  screen.attemptLeave(action);
  screen.choose('확인');
  screen.render();
  assert.deepEqual(screen.actions, [action]);
  assert.equal(screen.updates.length, 0);
});

test('photo changes trigger confirmation and can be discarded without saving', async () => {
  const screen = profileEditor();
  screen.setPhoto('file:///new-avatar.jpg');
  await screen.field('프로필 사진 변경').props.onPress();
  screen.setPhoto('file:///new-background.jpg');
  await screen.field('프로필 배경 사진 변경').props.onPress();
  const action = { type: 'RESET', payload: { routes: [{ name: 'MainTabs' }] } };
  screen.attemptLeave(action);
  screen.choose('확인');
  screen.render();
  assert.equal(screen.updates.length, 0);
  assert.deepEqual(screen.actions, [action]);
});

test('the header save persists photos once and leaves without a discard prompt', async () => {
  const screen = profileEditor();
  screen.setPhoto('file:///new-avatar.jpg');
  await screen.field('프로필 사진 변경').props.onPress();
  screen.setPhoto('file:///new-background.jpg');
  await screen.field('프로필 배경 사진 변경').props.onPress();
  const save = screen.find(node => node.type === 'AppHeader').props.rightActions[0].onPress;
  save();
  save();
  await settle();
  screen.render();
  assert.equal(screen.updates.length, 1);
  assert.deepEqual(screen.updates[0], { name: '테스트유저', avatarImageUri: 'file:///new-avatar.jpg', backgroundImageUri: 'file:///new-background.jpg' });
  assert.deepEqual(screen.actions, [{ type: 'GO_BACK' }]);
  assert.equal(screen.confirmations.length, 0);
});

test('invalid or failed saves keep the draft and permit retrying', async () => {
  const screen = profileEditor();
  screen.field('닉네임 입력').props.onChangeText('');
  screen.find(node => node.type === 'AppHeader').props.rightActions[0].onPress();
  await settle();
  assert.equal(screen.updates.length, 0);
  assert.equal(screen.actions.length, 0);
  screen.field('닉네임 입력').props.onChangeText('새닉네임');
  screen.setUpdate(async () => { throw new Error('저장 실패'); });
  screen.find(node => node.type === 'AppHeader').props.rightActions[0].onPress();
  await settle();
  assert.equal(screen.actions.length, 0);
  assert.equal(screen.notices[0][0], '저장 실패');
  assert.equal(screen.field('닉네임 입력').props.value, '새닉네임');
  screen.setUpdate(async () => {});
  screen.find(node => node.type === 'AppHeader').props.rightActions[0].onPress();
  await settle();
  screen.render();
  assert.deepEqual(screen.actions, [{ type: 'GO_BACK' }]);
});

test('back navigation during a pending save stays blocked without prompting again', async () => {
  const screen = profileEditor();
  let finish;
  screen.setUpdate(() => new Promise(resolve => { finish = resolve; }));
  screen.field('닉네임 입력').props.onChangeText('새닉네임');
  screen.find(node => node.type === 'AppHeader').props.rightActions[0].onPress();
  screen.attemptLeave();
  assert.equal(screen.actions.length, 0);
  assert.equal(screen.confirmations.length, 0);
  assert.equal(screen.field('닉네임 입력').props.editable, false);
  finish();
  await settle();
  screen.render();
  assert.deepEqual(screen.actions, [{ type: 'GO_BACK' }]);
});
