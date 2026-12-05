const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const test = require('node:test');
const ts = require('typescript');
const { createServices } = require('./helpers/loadServices.cjs');

// 내 구독 카드의 해지 버튼 두 가지 (S15P31C109-290·388)
// - 자동 갱신 해지: ACTIVE일 때만
// - 지금 해지: ACTIVE·CANCEL_SCHEDULED. 누르면 환불 미리보기를 불러와 확인 창을 연다

const active = { planCode: 'PRO', status: 'ACTIVE', startedAt: '2026-11-01T00:00:00+09:00',
  expiresAt: '2026-12-01T00:00:00+09:00', autoRenew: true, nextBillingAt: '2026-12-01T00:00:00+09:00',
  card: { cardId: '3', company: '신한', maskedNumber: '5365****333*' }, renewalPending: false };
const preview = { planCode: 'PRO', paidAmount: 4900, periodStartedAt: '2026-11-01T00:00:00+09:00',
  periodEndsAt: '2026-12-01T00:00:00+09:00', remainingDays: 20, totalDays: 30, refundAmount: 3266 };
const free = { planCode: 'FREE', status: null, startedAt: null, expiresAt: null, autoRenew: false,
  nextBillingAt: null, card: null, renewalPending: false };

function card(subscription, overrides = {}) {
  const services = createServices();
  const { ApiError } = services.load('src/services/apiClient.ts');
  const slots = [];
  let index = 0;
  const calls = { preview: 0, terminate: 0, reload: 0, terminated: 0, changed: [], alerts: [] };
  const React = {
    Fragment: 'Fragment',
    createElement: (type, props, ...children) => ({ type, props: props || {}, children }),
    useState(initial) {
      const position = index++;
      if (!(position in slots)) slots[position] = initial;
      return [slots[position], value => { slots[position] = typeof value === 'function' ? value(slots[position]) : value; }];
    },
    useRef(initial) {
      const position = index++;
      if (!(position in slots)) slots[position] = { current: initial };
      return slots[position];
    },
  };
  const service = {
    getTerminatePreview: async () => { calls.preview++; return overrides.preview ? overrides.preview() : preview; },
    terminateSubscription: async () => { calls.terminate++; return overrides.terminate ? overrides.terminate()
      : { subscription: free, refund: { refundId: '5', amount: 3266, status: 'DONE' } }; },
    cancelSubscription: async () => active,
  };
  const imports = {
    react: React,
    'react-native': { View: 'View', StyleSheet: { create: styles => styles } },
    '../common/AppText': { Text: 'Text' },
    '../common/PrimaryButton': { PrimaryButton: 'PrimaryButton' },
    '../common/ConfirmDialog': { ConfirmDialog: 'ConfirmDialog' },
    '../../state/NoticeContext': { useNotice: () => ({ alert: async message => { calls.alerts.push(message); } }) },
    '../../services/subscriptionService': { ...services.load('src/services/subscriptionService.ts'), subscriptionService: service },
  };
  for (const theme of ['colors', 'spacing', 'typography']) imports[`../../theme/${theme}`] = services.load(`src/theme/${theme}.ts`);
  const source = fs.readFileSync(path.join(__dirname, '../src/components/subscription/MySubscriptionCard.tsx'), 'utf8');
  const code = ts.transpileModule(source, { compilerOptions: {
    module: ts.ModuleKind.CommonJS, jsx: ts.JsxEmit.React, esModuleInterop: true,
  } }).outputText;
  const module = { exports: {} };
  new Function('require', 'module', 'exports', code)(name => {
    assert.ok(Object.hasOwn(imports, name), name);
    return imports[name];
  }, module, module.exports);
  const props = { subscription, planName: code => ({ PRO: 'Pro', MAX: 'Max', FREE: 'Free' })[code],
    onChanged: next => calls.changed.push(next), onReload: async () => { calls.reload++; },
    onTerminated: () => { calls.terminated++; } };
  function render() {
    index = 0;
    return module.exports.MySubscriptionCard(props);
  }
  function nodes(node) {
    if (!node || typeof node !== 'object') return [];
    return [node, ...node.children.flat(Infinity).flatMap(nodes)];
  }
  const button = title => nodes(render()).find(node => node.type === 'PrimaryButton' && node.props.title === title);
  const dialog = title => nodes(render()).find(node => node.type === 'ConfirmDialog' && node.props.title === title);
  return { button, dialog, calls, ApiError, module: module.exports };
}

const flush = () => new Promise(resolve => setImmediate(resolve));

test('active subscription shows both renamed auto-renew cancel and terminate now buttons', () => {
  const view = card(active);
  assert.ok(view.button('자동 갱신 해지'));
  assert.ok(view.button('지금 해지'));
  assert.equal(view.button('구독 해지'), undefined);
  assert.equal(view.dialog('지금 해지').props.visible, false);
});

test('cancel scheduled subscription can still terminate now but not cancel again', () => {
  const view = card({ ...active, status: 'CANCEL_SCHEDULED', autoRenew: false, nextBillingAt: null });
  assert.equal(view.button('자동 갱신 해지'), undefined);
  assert.ok(view.button('지금 해지'));
});

test('free plan without a contract shows no cancel buttons', () => {
  const view = card(free);
  assert.equal(view.button('자동 갱신 해지'), undefined);
  assert.equal(view.button('지금 해지'), undefined);
});

test('terminate now loads the preview first and shows the refund and the loss of the remaining period', async () => {
  const view = card(active);
  view.button('지금 해지').props.onPress();
  await flush();
  assert.equal(view.calls.preview, 1);
  assert.equal(view.calls.terminate, 0);   // 확인 전에는 해지하지 않는다
  const dialog = view.dialog('지금 해지');
  assert.equal(dialog.props.visible, true);
  assert.equal(dialog.props.isDestructive, true);
  assert.match(dialog.props.message, /남은 20일\(전체 30일\)만큼 3,266원을 결제한 카드로 환불해 드려요\./);
  assert.match(dialog.props.message, /바로 Free 플랜으로 바뀌고 남은 이용 기간은 사라져요/);
});

test('zero refund preview says there is no refund amount', () => {
  const { module } = card(active);
  const message = module.terminateConfirmMessage({ ...preview, remainingDays: 0, refundAmount: 0 });
  assert.match(message, /^남은 이용 기간이 없어 환불 금액은 없어요\./);
  assert.doesNotMatch(message, /0원/);
});

test('preview failure does not open the dialog and reloads when the server state differs', async () => {
  let view;
  view = card(active, { preview: () => { throw new view.ApiError('NO_PAID_SUBSCRIPTION', 'm', 409); } });
  view.button('지금 해지').props.onPress();
  await flush();
  assert.equal(view.dialog('지금 해지').props.visible, false);
  assert.deepEqual(view.calls.alerts, ['해지할 유료 구독이 없어요.']);
  assert.equal(view.calls.reload, 1);
});

test('double press loads the preview once', async () => {
  const view = card(active);
  const press = view.button('지금 해지').props.onPress;
  press();
  press();
  await flush();
  assert.equal(view.calls.preview, 1);
});

test('confirm terminates once, applies the FREE subscription and closes the dialog', async () => {
  const view = card(active);
  view.button('지금 해지').props.onPress();
  await flush();
  const confirm = view.dialog('지금 해지').props.onConfirm;
  confirm();
  confirm();   // 연타
  await flush();
  assert.equal(view.calls.terminate, 1);
  assert.deepEqual(view.calls.changed.map(next => next.planCode), ['FREE']);
  assert.equal(view.dialog('지금 해지').props.visible, false);
  assert.equal(view.calls.alerts.length, 1);
  assert.match(view.calls.alerts[0], /3,266원을 결제한 카드로 환불했어요/);
  // 결제 내역을 다시 불러오게 알린다
  assert.equal(view.calls.terminated, 1);
});

test('result notice differs by refund status and always says the plan is now Free', () => {
  const { module } = card(active);
  const message = refund => module.terminateResultMessage({ subscription: free, refund });
  const done = message({ refundId: '5', amount: 3266, status: 'DONE' });
  const requested = message({ refundId: '5', amount: 3266, status: 'REQUESTED' });
  const failed = message({ refundId: '5', amount: 3266, status: 'FAILED' });
  const none = message(null);
  for (const text of [done, requested, failed, none]) assert.match(text, /^구독을 해지했어요\. 지금부터 Free 플랜으로 이용해요\./);
  assert.match(done, /3,266원을 결제한 카드로 환불했어요/);
  assert.match(requested, /3,266원 환불은 처리 중이에요\. 완료되면 결제 내역에 '환불 완료'로 표시돼요/);
  assert.match(failed, /3,266원 환불이 처리되지 않았어요\. 관리자가 확인한 뒤 처리해 드릴게요/);
  assert.match(none, /환불 금액은 없어요/);
});

test('terminate timeout closes the dialog, warns not to retry and reloads', async () => {
  let view;
  view = card(active, { terminate: () => { throw new view.ApiError('REQUEST_TIMEOUT', 'm'); } });
  view.button('지금 해지').props.onPress();
  await flush();
  view.dialog('지금 해지').props.onConfirm();
  await flush();
  assert.equal(view.dialog('지금 해지').props.visible, false);
  assert.deepEqual(view.calls.changed, []);
  assert.match(view.calls.alerts[0], /다시 해지하지 말고/);
  assert.equal(view.calls.reload, 1);
  // 서버에서 해지됐을 수 있어 결제 내역도 다시 불러온다
  assert.equal(view.calls.terminated, 1);
});

test('terminate rejected without a state change does not reload anything', async () => {
  let view;
  view = card(active, { terminate: () => { throw new view.ApiError('MEMBER_SUSPENDED', '이용이 제한된 회원입니다.', 403); } });
  view.button('지금 해지').props.onPress();
  await flush();
  view.dialog('지금 해지').props.onConfirm();
  await flush();
  assert.deepEqual(view.calls.alerts, ['이용이 제한된 회원입니다.']);
  assert.equal(view.calls.reload, 0);
  assert.equal(view.calls.terminated, 0);
});
