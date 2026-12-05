// 확인 버튼 하나짜리 앱 테마 안내창 테스트 (S15P31C109-307)
// 짧은 안내(showNotice)는 noticeStore 쪽 기능이라 여기서 다루지 않는다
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

// 렌더러 없이 Provider를 여러 번 호출해 보기 위한 최소 훅 구현 (호출 순서대로 슬롯에 보관)
function createHookRuntime() {
  const slots = [];
  let index = 0;
  const slot = (create) => {
    const i = index++;
    if (!(i in slots)) slots[i] = create();
    return slots[i];
  };
  const fakeReact = {
    ...React,
    useRef: (value) => slot(() => ({ current: value })),
    useCallback: (fn) => slot(() => fn),
    useMemo: (factory) => slot(factory),
    useContext: () => null,
    useReducer: (reducer, initial) => {
      const box = slot(() => ({ state: initial }));
      return [box.state, (action) => { box.state = reducer(box.state, action); }];
    },
  };
  return { fakeReact, reset: () => { index = 0; } };
}

const ConfirmDialog = 'ConfirmDialog';

function loadNotice(fakeReact = React) {
  return load('src/state/NoticeContext.tsx', {
    react: fakeReact,
    '../components/common/ConfirmDialog': { ConfirmDialog },
  });
}

function mountProvider() {
  const runtime = createHookRuntime();
  const notice = loadNotice(runtime.fakeReact);
  return () => {
    runtime.reset();
    const tree = notice.NoticeProvider({ children: 'screen' });
    const [screen, dialog] = tree.props.children;
    return { api: tree.props.value, screen, dialog };
  };
}

const { noticeReducer, initialNoticeState } = loadNotice();

test('reducer: 안내창은 들어온 순서대로 쌓이고, 닫은 것만 빠진다', () => {
  let state = noticeReducer(initialNoticeState, { type: 'alert', dialog: { id: 1, message: '첫째' } });
  state = noticeReducer(state, { type: 'alert', dialog: { id: 2, message: '둘째' } });
  assert.deepEqual(state.dialogs.map((dialog) => dialog.message), ['첫째', '둘째']);
  state = noticeReducer(state, { type: 'close', id: 1 });
  assert.deepEqual(state.dialogs.map((dialog) => dialog.message), ['둘째']);
});

test('Provider: 처음에는 화면만 있고 안내창은 숨김, 버튼은 하나', () => {
  const render = mountProvider();
  const { screen, dialog, api } = render();
  assert.equal(screen, 'screen');
  assert.equal(dialog.type, ConfirmDialog);
  assert.equal(dialog.props.visible, false);
  assert.equal(dialog.props.cancelText, null);
  assert.deepEqual(Object.keys(api), ['alert']);
});

test('Provider: alert는 하나씩 보여 주고, 확인을 누르면 그 안내의 Promise가 끝난다', async () => {
  const render = mountProvider();
  const { api } = render();
  const closed = [];
  api.alert('구독이 시작되었습니다.').then(() => closed.push('first'));
  api.alert('두 번째', { title: '알림', confirmText: '좋아요' }).then(() => closed.push('second'));

  let { dialog } = render();
  assert.equal(dialog.props.visible, true);
  assert.equal(dialog.props.message, '구독이 시작되었습니다.');
  assert.equal(dialog.props.title, undefined);

  dialog.props.onConfirm();
  await Promise.resolve();
  assert.deepEqual(closed, ['first']);

  ({ dialog } = render());
  assert.equal(dialog.props.message, '두 번째');
  assert.equal(dialog.props.title, '알림');
  assert.equal(dialog.props.confirmText, '좋아요');

  dialog.props.onCancel(); // Android 뒤로가기도 닫기
  await Promise.resolve();
  assert.deepEqual(closed, ['first', 'second']);
  assert.equal(render().dialog.props.visible, false);
});

test('Provider: 빈 문구는 띄우지 않고 바로 끝난다', async () => {
  const render = mountProvider();
  const { api } = render();
  await api.alert('');
  assert.equal(render().dialog.props.visible, false);
});
