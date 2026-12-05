const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const test = require('node:test');
const React = require('react');
const ts = require('typescript');
const { createServices } = require('./helpers/loadServices.cjs');

const services = createServices();
const { privacyPolicy } = services.load('src/content/privacyPolicy.ts');
const hookReact = {
  ...React,
  useRef: current => ({ current }),
  useState: initial => [initial, () => {}],
  useEffect: () => {},
  useCallback: callback => callback,
};

function load(relative, overrides = {}) {
  const imports = {
    react: hookReact,
    'react-native': {
      View: 'View', ScrollView: 'ScrollView', TouchableOpacity: 'Button', TextInput: 'Input',
      Platform: { OS: 'android' }, Keyboard: { dismiss() {} },
      StyleSheet: { create: styles => styles, hairlineWidth: 0.5 },
    },
    '../../content/privacyPolicy': { privacyPolicy },
    '../../navigation/NavigationContext': { useNavigation: () => ({ goBack() {}, navigate() {} }) },
    '../../state/noticeStore': { showNotice() {} },
    '../../state/AppContext': { useApp: () => ({ register() {} }) },
    '../../services/apiConfig': { REGISTRATION_TERMS: [] },
    '../../services/apiClient': services.load('src/services/apiClient.ts'),
    '../../utils/authValidation': services.load('src/utils/authValidation.ts'),
    '../../utils/birthdayCalendar': services.load('src/utils/birthdayCalendar.ts'),
  };
  for (const theme of ['colors', 'spacing', 'typography']) {
    imports['../../theme/' + theme] = services.load('src/theme/' + theme + '.ts');
  }
  for (const component of ['AppHeader', 'KeyboardScreen', 'Icon', 'PrimaryButton', 'FieldError', 'BirthdayPickerDialog']) {
    imports['../../components/common/' + component] = { [component]: component };
  }
  imports['../../components/common/AppText'] = { Text: 'Text' };
  Object.assign(imports, overrides);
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

function nodes(node) {
  return React.isValidElement(node)
    ? [node, ...React.Children.toArray(node.props.children).flatMap(nodes)] : [];
}

test('privacy preview includes the declared privacy policy and supplied contact', () => {
  const { PrivacyPolicyScreen } = load('src/screens/more/PrivacyPolicyScreen.tsx');
  const tree = PrivacyPolicyScreen();
  const text = nodes(tree).filter(node => node.type === 'Text').map(node => React.Children.toArray(node.props.children).join('')).join('\n');
  assert.ok(text.includes('검토용 초안'));
  assert.ok(text.includes('시행일 확정 전'));
  assert.ok(text.includes('변경 내용과 이전 방침은 별도 안내합니다.'));
  assert.equal(text.includes('시행일과 변경 안내'), false);
  assert.ok(text.includes('hello@peachfive.co.kr'));
  assert.ok(text.includes('회원 탈퇴 시 개인정보를 즉시 삭제합니다.'));
  assert.ok(text.includes('피치톡은 이용자의 개인정보를 국외로 이전하지 않습니다.'));
  assert.equal(text.includes('맞춤형 광고'), false);
  assert.equal(text.includes('위탁'), false);
  assert.equal(/ssafy/i.test(text), false);
  assert.equal(text.includes('담당부서'), false);
  assert.equal(text.includes('확정이 필요한 사항'), false);
  assert.equal(text.includes('게시 전 확인이 필요한 내용'), false);
  assert.equal(text.includes('확정해야'), false);
  assert.equal(privacyPolicy.sections.find(section => section.id === 'contact').details
    .find(detail => detail.label === '운영 주체').value, '피치파이브');
  assert.equal(text.includes('000-0000-0000'), false);
  assert.equal(privacyPolicy.sections.some(section => section.links?.some(link => link.url.startsWith('mailto:'))), false);
  assert.equal(nodes(tree).filter(node => node.props.accessibilityLabel?.endsWith('항목으로 이동')).length, 5);
  assert.deepEqual(privacyPolicy.topics.flatMap(topic => topic.sectionIds).sort(),
    privacyPolicy.sections.map(section => section.id).sort());
  for (const section of privacyPolicy.sections) {
    for (const paragraph of section.paragraphs) assert.ok(text.includes(paragraph), section.id);
  }
  for (const id of ['ai', 'sharing', 'rights', 'children-and-decisions']) {
    const section = privacyPolicy.sections.find(item => item.id === id);
    assert.ok(section && text.includes(section.title), id);
  }
});

test('contents scroll to measured topics and external link failures show a notice', async () => {
  const refs = [], scrolled = [], opened = [], notices = [];
  const { PrivacyPolicyScreen } = load('src/screens/more/PrivacyPolicyScreen.tsx', {
    react: { ...hookReact, useRef: current => { const ref = { current }; refs.push(ref); return ref; } },
    'react-native': {
      View: 'View', ScrollView: 'ScrollView', TouchableOpacity: 'Button',
      StyleSheet: { create: styles => styles, hairlineWidth: 0.5 },
      Linking: { openURL: async url => { opened.push(url); throw new Error('unavailable'); } },
    },
    '../../state/noticeStore': { showNotice: (...args) => notices.push(args) },
  });
  const elements = nodes(PrivacyPolicyScreen());
  refs[0].current = { scrollTo: options => scrolled.push(options) };
  const sections = elements.filter(node => node.props.onLayout);
  const index = privacyPolicy.topics.findIndex(topic => topic.id === 'rights');
  sections[index].props.onLayout({ nativeEvent: { layout: { y: 2500 } } });
  elements.find(node => node.props.accessibilityLabel === '이용자의 권리와 문의 항목으로 이동').props.onPress();
  assert.deepEqual(scrolled, [{ y: 2484, animated: true }]);
  elements.find(node => node.props.accessibilityRole === 'link'
    && React.Children.toArray(node.props.children).some(child => child.props?.children === '개인정보침해 신고센터')).props.onPress();
  await new Promise(resolve => setImmediate(resolve));
  assert.deepEqual(opened, ['https://privacy.kisa.or.kr/']);
  assert.equal(notices.length, 1);
});

function registration(privacyUrl, privacyVersion) {
  let index = 0;
  const values = ['사용자', 'member@example.test', 'Password1', 'Password1', false, false, '2000-01-01', false, [true, true]];
  const navigated = [], opened = [];
  let registered = 0;
  const { RegisterScreen } = load('src/screens/auth/RegisterScreen.tsx', {
    react: {
      ...hookReact,
      useState(initial) {
        const currentIndex = index++;
        const value = currentIndex < values.length ? values[currentIndex] : initial;
        return [value, () => {}];
      },
    },
    'react-native': {
      View: 'View', ScrollView: 'ScrollView', TouchableOpacity: 'Button', TextInput: 'Input',
      Platform: { OS: 'android' }, StyleSheet: { create: styles => styles },
      Linking: { openURL: async url => { opened.push(url); } },
    },
    '../../navigation/NavigationContext': { useNavigation: () => ({ navigate: name => navigated.push(name), goBack() {} }) },
    '../../state/AppContext': { useApp: () => ({ register: async () => { registered++; } }) },
    '../../services/apiConfig': { REGISTRATION_TERMS: [
      { termsType: 'TERMS_OF_SERVICE', label: '이용약관', url: 'https://example.test/terms', version: '1' },
      { termsType: 'PRIVACY_POLICY', label: '개인정보처리방침', url: privacyUrl, version: privacyVersion },
    ] },
  });
  const elements = nodes(RegisterScreen());
  const contentButtons = elements.filter(node => node.type === 'Button'
    && React.Children.toArray(node.props.children).some(child => child.props?.children === '내용 보기'));
  return { contentButtons, complete: elements.find(node => node.props.title === '회원가입 완료'),
    navigated, opened, get registered() { return registered; } };
}

test('an unconfigured registration policy can be previewed without authorizing signup', async () => {
  const screen = registration('', '');
  assert.equal(screen.contentButtons[1].props.disabled, false);
  screen.contentButtons[1].props.onPress();
  assert.deepEqual(screen.navigated, ['PrivacyPolicy']);
  assert.equal(screen.complete.props.disabled, true);
  await screen.complete.props.onPress();
  assert.equal(screen.registered, 0);
});

test('configured registration consent continues to open the versioned published policy', () => {
  const screen = registration('https://example.test/privacy', '2026-11');
  screen.contentButtons[1].props.onPress();
  assert.deepEqual(screen.opened, ['https://example.test/privacy']);
  assert.deepEqual(screen.navigated, []);
  assert.equal(screen.complete.props.disabled, false);
});
