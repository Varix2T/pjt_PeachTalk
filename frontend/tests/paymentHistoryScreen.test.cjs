const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const test = require('node:test');
const ts = require('typescript');
const { createServices } = require('./helpers/loadServices.cjs');

async function paymentHistory() {
  const services = createServices();
  const slots = [];
  let index = 0, effects = [], focused = false;
  const calls = [];
  const first = { paymentId: '10', orderName: '피치톡 Pro 1개월', planCode: 'PRO', amount: 9900,
    type: 'FIRST', approvedAt: '2026-11-06T14:30:12+09:00', card: null };
  const second = { ...first, paymentId: '9', type: 'RENEWAL', card: { company: '테스트카드', maskedNumber: '****1234' } };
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
    useEffect(callback) {
      const position = index++;
      if (!(position in slots)) { slots[position] = true; effects.push(callback); }
    },
    useCallback: callback => callback,
  };
  const imports = {
    react: React,
    'react-native': { View: 'View', FlatList: 'FlatList', TouchableOpacity: 'Button', ActivityIndicator: 'Loading',
      StyleSheet: { create: styles => styles, hairlineWidth: 0.5 } },
    '@react-navigation/native': { useFocusEffect(callback) { if (!focused) { focused = true; effects.push(callback); } } },
    '../../services/subscriptionService': { ...services.load('src/services/subscriptionService.ts'), subscriptionService: {
      getPlans: async () => [],
      getMySubscription: async () => ({ planCode: 'PRO', status: 'ACTIVE' }),
      getPaymentHistory: async page => { calls.push(page); return { items: page === 0 ? [first] : [first, second], hasNext: page === 0 }; },
    } },
    '../../state/AppContext': { useApp: () => ({ setCurrentPlan() {} }) },
    '../../navigation/NavigationContext': { useNavigation: () => ({ goBack() {} }) },
    '../../components/common/AppText': { Text: 'Text' },
    '../../components/common/FeedbackStates': { EmptyState: 'Empty', ErrorState: 'Error', LoadingState: 'Loading' },
    '../../components/subscription/MySubscriptionCard': { MySubscriptionCard: 'SubscriptionCard' },
  };
  for (const component of ['AppHeader', 'PrimaryButton']) imports[`../../components/common/${component}`] = { [component]: component };
  for (const theme of ['colors', 'spacing', 'typography']) imports[`../../theme/${theme}`] = services.load(`src/theme/${theme}.ts`);
  const source = fs.readFileSync(path.join(__dirname, '../src/screens/more/PaymentHistoryScreen.tsx'), 'utf8');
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
    const tree = module.exports.PaymentHistoryScreen();
    effects.forEach(callback => callback());
    return tree;
  }
  function nodes(node) {
    if (!node || typeof node !== 'object') return [];
    return [node, ...node.children.flat(Infinity).flatMap(nodes)];
  }
  const list = () => nodes(render()).find(node => node.type === 'FlatList');
  const entry = item => list().props.renderItem({ item });
  const findText = (tree, text) => nodes(tree).find(node => node.type === 'Text' && node.children.join('') === text);
  const toggle = item => nodes(entry(item)).find(node => node.props.accessibilityState).props.onPress();
  render();
  await new Promise(resolve => setImmediate(resolve));
  const subscriptionCard = () => nodes(list().props.ListHeaderComponent).find(node => node.type === 'SubscriptionCard');
  return { list, entry, findText, toggle, subscriptionCard, first, second, calls };
}

test('refund status shows a badge next to the payment and nothing when there is no refund', async () => {
  const screen = await paymentHistory();
  const badge = (refundStatus) => {
    const row = screen.entry({ ...screen.first, refundStatus });
    return ['환불 완료', '환불 처리 중', '환불 실패'].filter(label => screen.findText(row, label));
  };
  assert.deepEqual(badge('DONE'), ['환불 완료']);
  assert.deepEqual(badge('REQUESTED'), ['환불 처리 중']);
  assert.deepEqual(badge('FAILED'), ['환불 실패']);
  assert.deepEqual(badge(null), []);
  // 금액은 보여 주지 않는다 (펼치기 전 줄에는 결제 금액도 없다)
  const row = screen.entry({ ...screen.first, refundStatus: 'DONE' });
  assert.equal(screen.findText(row, '결제 금액 9,900원'), undefined);
});

test('finishing an immediate termination reloads the payment history from the first page', async () => {
  const screen = await paymentHistory();
  assert.deepEqual(screen.calls, [0]);
  screen.subscriptionCard().props.onTerminated();
  await new Promise(resolve => setImmediate(resolve));
  assert.deepEqual(screen.calls, [0, 0]);
});

test('payment history uses date headings, a compact payment row and an expandable details action', async () => {
  const screen = await paymentHistory();
  const row = screen.entry(screen.first);
  assert.equal(row.props.style.backgroundColor, undefined);
  assert.equal(row.props.style.borderRadius, undefined);
  assert.equal(row.props.style.borderBottomWidth, 0.5);
  assert.deepEqual(row.children[0].children, ['2026.11.06']);
  assert.ok(screen.findText(row, '결제'));
  assert.ok(screen.findText(row, screen.first.orderName));
  assert.ok(screen.findText(row, '자세히 보기'));
  screen.toggle(screen.first);
  const details = screen.entry(screen.first);
  assert.ok(screen.findText(details, '결제 금액 9,900원'));
  assert.ok(screen.findText(details, '결제 일시 2026.11.06 14:30'));
  assert.equal(screen.findText(details, '결제 유형 첫 결제'), undefined);
  assert.ok(screen.findText(details, '접기'));
  screen.toggle(screen.first);
  assert.equal(screen.findText(screen.entry(screen.first), '결제 금액 9,900원'), undefined);
});

test('details retain card information, hide renewal type and pagination avoids duplicate payments', async () => {
  const screen = await paymentHistory();
  screen.list().props.onEndReached();
  await new Promise(resolve => setImmediate(resolve));
  assert.deepEqual(screen.calls, [0, 1]);
  assert.deepEqual(screen.list().props.data.map(item => item.paymentId), ['10', '9']);
  screen.toggle(screen.second);
  const details = screen.entry(screen.second);
  assert.equal(screen.findText(details, '결제 유형 정기 결제'), undefined);
  assert.ok(screen.findText(details, '결제 카드 테스트카드 ****1234'));
  screen.list().props.onEndReached();
  assert.deepEqual(screen.calls, [0, 1]);
});
