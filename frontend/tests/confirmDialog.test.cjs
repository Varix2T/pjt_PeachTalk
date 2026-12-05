// 확인 대화상자 테스트: 기존 버튼 2개 동작 유지 + 안내창용 버튼 1개·제목 생략 (S15P31C109-307)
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
const PrimaryButton = 'PrimaryButton';
const { ConfirmDialog } = load('src/components/common/ConfirmDialog.tsx', {
  react: React,
  'react-native': { Modal: 'Modal', View: 'View', StyleSheet: { create: (styles) => styles } },
  './AppText': { Text },
  './PrimaryButton': { PrimaryButton },
  '../../theme/colors': { colors: { textPrimary: '#111', textSecondary: '#666' } },
  '../../theme/spacing': { spacing: { xs: 4, sm: 8, lg: 16, xl: 20 } },
  '../../theme/typography': { fontSize: { title: 18, base: 15 }, fontWeight: { bold: '700' } },
});

// 트리에서 조건에 맞는 요소를 모두 찾는다
function findAll(node, predicate, found = []) {
  if (!node || typeof node !== 'object') return found;
  if (Array.isArray(node)) { node.forEach((child) => findAll(child, predicate, found)); return found; }
  if (predicate(node)) found.push(node);
  findAll(node.props && node.props.children, predicate, found);
  return found;
}
const buttons = (tree) => findAll(tree, (node) => node.type === PrimaryButton);
const texts = (tree) => findAll(tree, (node) => node.type === Text);
const noop = () => {};

test('보이지 않으면 아무것도 그리지 않는다', () => {
  assert.equal(ConfirmDialog({ visible: false, title: '제목', message: '문구', onConfirm: noop, onCancel: noop }), null);
});

test('기존 사용법: 제목·문구와 취소·확인 버튼 2개', () => {
  const onCancel = () => 'cancel';
  const onConfirm = () => 'confirm';
  const tree = ConfirmDialog({ visible: true, title: '카드 삭제', message: '삭제할까요?', confirmText: '삭제', isDestructive: true, onConfirm, onCancel });
  assert.equal(tree.props.onRequestClose, onCancel);
  assert.deepEqual(texts(tree).map((node) => node.props.children), ['카드 삭제', '삭제할까요?']);
  const [cancel, confirm] = buttons(tree);
  assert.equal(buttons(tree).length, 2);
  assert.equal(cancel.props.title, '취소');
  assert.equal(cancel.props.onPress, onCancel);
  assert.equal(confirm.props.title, '삭제');
  assert.equal(confirm.props.variant, 'danger');
  assert.equal(confirm.props.onPress, onConfirm);
});

test('안내창: cancelText null이면 확인 버튼 하나, 뒤로가기는 onCancel', () => {
  const onCancel = () => 'close';
  const onConfirm = () => 'ok';
  const tree = ConfirmDialog({ visible: true, message: '구독이 시작되었습니다.', cancelText: null, onConfirm, onCancel });
  assert.equal(buttons(tree).length, 1);
  assert.equal(buttons(tree)[0].props.title, '확인');
  assert.equal(buttons(tree)[0].props.onPress, onConfirm);
  assert.equal(tree.props.onRequestClose, onCancel);
});

test('제목이 없으면 문구만 진하게 보여 주고 화면 낭독기에 알린다', () => {
  const tree = ConfirmDialog({ visible: true, message: '구독이 시작되었습니다.', cancelText: null, onConfirm: noop, onCancel: noop });
  const allTexts = texts(tree);
  assert.equal(allTexts.length, 1);
  assert.equal(allTexts[0].props.children, '구독이 시작되었습니다.');
  assert.equal(allTexts[0].props.style[1].color, '#111');
  const dialog = findAll(tree, (node) => node.props && node.props.accessibilityViewIsModal)[0];
  assert.equal(dialog.props.accessibilityLiveRegion, 'polite');
});
