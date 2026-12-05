// 입력 칸 아래 오류 표시 공통 컴포넌트 테스트 (S15P31C109-300)
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const test = require('node:test');
const ts = require('typescript');
const React = require('react');

function load(relative, imports = {}) {
  const source = fs.readFileSync(path.join(__dirname, '..', relative), 'utf8');
  const js = ts.transpileModule(source, { compilerOptions: { module: ts.ModuleKind.CommonJS, jsx: ts.JsxEmit.React, esModuleInterop: true } }).outputText;
  const module = { exports: {} };
  new Function('require', 'module', 'exports', js)((id) => {
    assert.ok(Object.hasOwn(imports, id), id);
    return imports[id];
  }, module, module.exports);
  return module.exports;
}

const Text = 'Text';
const Icon = 'Icon';
const { FieldError } = load('src/components/common/FieldError.tsx', {
  react: React,
  'react-native': { View: 'View', StyleSheet: { create: (styles) => styles } },
  './AppText': { Text },
  './Icon': { Icon },
  '../../theme/colors': { colors: { error: '#E00' } },
  '../../theme/spacing': { spacing: { sm: 8 } },
  '../../theme/typography': { fontSize: { xs: 12 } },
});

test('문구가 없으면 아무것도 그리지 않는다', () => {
  assert.equal(FieldError({ message: '' }), null);
  assert.equal(FieldError({ message: null }), null);
  assert.equal(FieldError({}), null);
});

test('문구가 있으면 경고 아이콘과 빨간 글씨 한 줄을 화면 낭독기에 알리며 보여 준다', () => {
  const tree = FieldError({ message: '이메일 형식이 올바르지 않습니다.' });
  assert.equal(tree.type, 'View');
  assert.equal(tree.props.accessibilityRole, 'alert');
  assert.equal(tree.props.accessibilityLiveRegion, 'polite');
  const [icon, text] = tree.props.children;
  assert.equal(icon.type, Icon);
  assert.equal(icon.props.name, 'alert');
  assert.equal(icon.props.color, '#E00');
  assert.equal(text.type, Text);
  assert.equal(text.props.children, '이메일 형식이 올바르지 않습니다.');
  assert.equal(text.props.style.color, '#E00');
});

test('화면마다 간격을 바꿀 수 있게 style을 기본 스타일 뒤에 붙인다', () => {
  const tree = FieldError({ message: '오류', style: { marginTop: 12 } });
  assert.deepEqual(tree.props.style[1], { marginTop: 12 });
  assert.equal(tree.props.style[0].marginTop, 8);
});
