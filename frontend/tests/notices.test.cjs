const assert = require('node:assert/strict');
const test = require('node:test');
const fs = require('node:fs');
const path = require('node:path');
const ts = require('typescript');
const { createServices } = require('./helpers/loadServices.cjs');

test('notices ignore blank messages and repeated notices without restarting their lifetime', () => {
  const store = createServices().load('src/state/noticeStore.ts');
  let updates = 0;
  const unsubscribe = store.subscribeNotice(() => updates++);
  store.showNotice('  ');
  assert.equal(store.getNotice(), null);
  store.showNotice('저장했어요.', { kind: 'success' });
  const first = store.getNotice();
  store.showNotice('저장했어요.', { kind: 'success' });
  assert.equal(store.getNotice(), first);
  assert.equal(updates, 1);
  unsubscribe();
  store.dismissNotice(first.id);
  assert.equal(store.getNotice(), null);
  assert.equal(updates, 1);
});

test('an older notice timeout cannot dismiss a newer notice or lose its action', () => {
  const store = createServices().load('src/state/noticeStore.ts');
  store.showNotice('이전 안내');
  const previous = store.getNotice();
  const action = { label: '보러가기', onPress() {} };
  store.showNotice('새 안내', { action });
  const current = store.getNotice();
  store.dismissNotice(previous.id);
  assert.equal(store.getNotice(), current);
  assert.equal(current.action, action);
  store.dismissNotice(current.id);
  assert.equal(store.getNotice(), null);
});

function banner(props) {
  const timers = new Map();
  let sequence = 0;
  let effect;
  class Value {
    constructor(value) { this.value = value; }
    interpolate() { return this.value; }
    stopAnimation() {}
    setValue(value) { this.value = value; }
  }
  const React = {
    createElement: (type, props, ...children) => ({ type, props, children }),
    useRef: value => ({ current: value }),
    useEffect: callback => { effect = callback; },
  };
  const native = {
    Animated: { View: 'AnimatedView', Value,
      timing: () => ({ start: callback => callback({ finished: true }) }) },
    TouchableOpacity: 'Button', StyleSheet: { create: value => value },
  };
  const module = { exports: {} };
  const source = fs.readFileSync(path.join(__dirname, '../src/components/common/SlideDownNotice.tsx'), 'utf8');
  const code = ts.transpileModule(source, { compilerOptions: {
    module: ts.ModuleKind.CommonJS, jsx: ts.JsxEmit.React, esModuleInterop: true,
  } }).outputText;
  new Function('require', 'module', 'exports', 'setTimeout', 'clearTimeout', code)(name => {
    if (name === 'react') return React;
    if (name === 'react-native') return native;
    if (name === './AppText') return { Text: 'Text' };
    if (name === './Icon') return { Icon: 'Icon' };
    if (name === '../../theme/colors') return { colors: createServices().load('src/theme/colors.ts').colors };
    throw new Error(name);
  }, module, module.exports,
  (callback, delay) => { const id = ++sequence; timers.set(id, { callback, delay }); return id; },
  id => timers.delete(id));
  const tree = module.exports.SlideDownNotice(props);
  const cleanup = effect();
  return { tree, timers, cleanup };
}

test('plain top notices do not capture touches, auto-hide and cancel their timer on unmount', () => {
  let hidden = 0;
  const notice = banner({ visible: true, message: '안내', onHidden: () => hidden++ });
  assert.equal(notice.tree.props.pointerEvents, 'none');
  assert.equal(notice.tree.children[1].props.accessibilityRole, 'alert');
  assert.equal([...notice.timers.values()][0].delay, 3000);
  notice.cleanup();
  assert.equal(notice.timers.size, 0);
  assert.equal(hidden, 0);

  const next = banner({ visible: true, message: '안내', onHidden: () => hidden++ });
  [...next.timers.values()][0].callback();
  assert.equal(hidden, 1);
  next.cleanup();
});

test('action notices expose a button, respect the safe-area offset and run the real action', () => {
  const events = [];
  const notice = banner({ visible: true, message: '저장했어요.', kind: 'success', topOffset: 40,
    onHidden: () => events.push('hide'), action: { label: '보러가기', onPress: () => events.push('navigate') } });
  assert.equal(notice.tree.props.pointerEvents, 'box-none');
  assert.equal(notice.tree.props.style[1].top, 40);
  assert.equal(notice.tree.children[0].props.name, 'check');
  const button = notice.tree.children[2];
  assert.equal(button.props.accessibilityRole, 'button');
  assert.equal(button.props.accessibilityLabel, '보러가기');
  assert.equal([...notice.timers.values()][0].delay, 5000);
  button.props.onPress();
  assert.deepEqual(events, ['hide', 'navigate']);
  notice.cleanup();
});
