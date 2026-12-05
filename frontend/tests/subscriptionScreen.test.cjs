const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const test = require('node:test');
const ts = require('typescript');
const { createServices } = require('./helpers/loadServices.cjs');

async function subscriptionScreen(currentPlan = 'FREE', width = 390, fontScale = 1) {
  const services = createServices();
  const slots = [];
  const navigation = [];
  let index = 0;
  let focused = false;
  let effects = [];
  const plans = ['FREE', 'PRO', 'MAX'].map((id, i) => ({
    id, name: id, priceText: `${i * 10000}원`, benefits: [`월 채팅 ${20 + i * 100}회`],
  }));
  const React = {
    createElement: (type, props, ...children) => ({ type, props: props || {}, children }),
    useState(initial) {
      const slot = index++;
      if (!Object.hasOwn(slots, slot)) slots[slot] = typeof initial === 'function' ? initial() : initial;
      return [slots[slot], value => { slots[slot] = value; }];
    },
    useCallback: callback => callback,
    useEffect(callback) {
      const slot = index++;
      if (!slots[slot]) { slots[slot] = true; effects.push(callback); }
    },
  };
  const imports = {
    react: React,
    'react-native': { View: 'View', ScrollView: 'ScrollView', Image: 'Image', Pressable: 'Card',
      StyleSheet: { create: value => value }, useWindowDimensions: () => ({ width, fontScale }) },
    '@react-navigation/native': { useFocusEffect(callback) { if (!focused) { focused = true; effects.push(callback); } } },
    '../../state/AppContext': { useApp: () => ({ currentPlan, setCurrentPlan: value => { currentPlan = value; } }) },
    '../../navigation/NavigationContext': { useNavigation: () => ({ goBack() {}, navigate: (...args) => navigation.push(args) }) },
    '../../services/subscriptionService': { subscriptionService: {
      getPlans: async () => plans, getMySubscription: async () => ({ planCode: currentPlan }),
    } },
    '../../services/paymentPending': { hasPendingPayment: () => false, clearPaymentPending() {} },
    '../../state/noticeStore': { showNotice() {} },
    '../../components/common/AppText': { Text: 'Text' },
    '../../components/common/AppHeader': { AppHeader: 'Header' },
    '../../components/common/PrimaryButton': { PrimaryButton: 'Button' },
  };
  for (const theme of ['colors', 'spacing', 'typography']) imports[`../../theme/${theme}`] = services.load(`src/theme/${theme}.ts`);
  const filename = path.join(__dirname, '../src/screens/subscription/SubscriptionScreen.tsx');
  const code = ts.transpileModule(fs.readFileSync(filename, 'utf8'), {
    compilerOptions: { module: ts.ModuleKind.CommonJS, jsx: ts.JsxEmit.React, esModuleInterop: true },
  }).outputText;
  const module = { exports: {} };
  new Function('require', 'module', 'exports', code)(name => {
    if (name.endsWith('.png')) {
      assert.ok(name.startsWith('../../../assets/subscription/'));
      const asset = path.resolve(path.dirname(filename), name);
      assert.equal(fs.readFileSync(asset).subarray(1, 4).toString(), 'PNG');
      return asset;
    }
    assert.ok(Object.hasOwn(imports, name), name);
    return imports[name];
  }, module, module.exports);
  function render() {
    index = 0;
    effects = [];
    const tree = module.exports.SubscriptionScreen();
    effects.forEach(callback => callback());
    return tree;
  }
  function nodes(node) {
    return node && typeof node === 'object' ? [node, ...node.children.flat(Infinity).flatMap(nodes)] : [];
  }
  render();
  await new Promise(resolve => setImmediate(resolve));
  return { render, nodes, navigation, plans };
}

test('membership rows bundle all three fruit images and retain server plan information', async () => {
  const screen = await subscriptionScreen();
  const nodes = screen.nodes(screen.render());
  const { colors } = createServices().load('src/theme/colors.ts');
  assert.equal(screen.render().props.style.backgroundColor, colors.membershipBackground);
  const header = nodes.find(node => node.type === 'Header');
  assert.equal(header.props.backgroundColor, colors.membershipBackground);
  assert.equal(header.props.textColor, colors.textPrimary);
  const images = nodes.filter(node => node.type === 'Image');
  assert.deepEqual(images.map(node => path.basename(node.props.source)), ['fruit-single.png', 'fruit-pair.png', 'fruit-trio.png']);
  assert.ok(images.every(node => node.props.resizeMode === 'contain'));
  for (const plan of screen.plans) {
    const benefit = nodes.find(node => node.type === 'Text' && node.children.includes(plan.benefits[0]));
    assert.equal(benefit.props.numberOfLines, 1);
    assert.equal(benefit.props.adjustsFontSizeToFit, true);
    const card = nodes.find(node => node.type === 'Card' && node.props.key === plan.id);
    assert.equal(card.props.style[0].paddingVertical, 8);
    assert.equal(card.props.style[0].marginBottom, 8);
  }
  assert.ok(nodes.some(node => node.type === 'Text' && node.children.includes('무료')));
  assert.ok(!nodes.some(node => node.type === 'Text' && node.children.includes('0원')));
  const pro = nodes.find(node => node.type === 'Card' && node.props.key === 'PRO');
  assert.equal(pro.props.disabled, false);
  const priceAreas = nodes.filter(node => node.type === 'View' && node.props.style?.minHeight === 44);
  assert.equal(priceAreas.length, 3);
  for (const area of priceAreas) {
    assert.equal(area.props.style.minHeight, 44);
    assert.equal(area.props.style.alignSelf, 'flex-end');
    assert.equal(area.props.style.alignItems, 'center');
    assert.equal(area.props.style.justifyContent, 'center');
  }
  const price = nodes.find(node => node.type === 'Text' && node.children.includes(screen.plans[1].priceText));
  assert.equal(price.props.style.fontSize, 20);
  assert.equal(price.props.style.color, colors.peachPrimary);
  pro.props.onPress();
  assert.deepEqual(screen.navigation.pop(), ['SubscriptionCheckout', { planCode: 'PRO' }]);
  nodes.find(node => node.type === 'Card' && node.props.key === 'MAX').props.onPress();
  assert.deepEqual(screen.navigation.pop(), ['SubscriptionCheckout', { planCode: 'MAX' }]);
  assert.ok(!nodes.some(node => node.type === 'Text' && node.children.includes('나의 멤버십')));
  assert.ok(!nodes.some(node => node.type === 'Text' && node.children.includes('멤버십 구성')));
  assert.ok(!nodes.some(node => node.type === 'Button' && node.props.title === '결제 내역'));
});

test('current paid plan stays disabled and free remains a non-purchasable row', async () => {
  const screen = await subscriptionScreen('PRO');
  const nodes = screen.nodes(screen.render());
  assert.equal(nodes.find(node => node.type === 'Card' && node.props.key === 'PRO').props.disabled, true);
  assert.ok(!nodes.some(node => node.type === 'Button' && node.props.title === screen.plans[0].priceText));
  assert.ok(nodes.some(node => node.type === 'Text' && node.children.join('').includes('해지하면')));
  const { colors } = createServices().load('src/theme/colors.ts');
  for (const current of ['FREE', 'PRO', 'MAX']) {
    const activeScreen = await subscriptionScreen(current);
    const allNodes = activeScreen.nodes(activeScreen.render());
    for (const plan of activeScreen.plans) {
      const card = allNodes.find(node => node.type === 'Card' && node.props.key === plan.id);
      const style = Object.assign({}, ...card.props.style.filter(Boolean));
      assert.equal(style.borderWidth, undefined);
      assert.equal(style.borderRightWidth, undefined);
      assert.equal(style.borderRightColor, undefined);
      assert.equal(style.backgroundColor, plan.id === current ? colors.peachLight : colors.white);
      assert.equal(style.borderRadius, 16);
      assert.equal(style.overflow, 'hidden');
      assert.equal(card.props.disabled, plan.id === current || plan.id === 'FREE');
      assert.equal(card.props.accessibilityState.selected, plan.id === current);
      const badge = card.children.find(node => node?.props?.style?.position === 'absolute');
      if (plan.id === current) {
        assert.equal(badge.props.style.position, 'absolute');
        assert.equal(badge.props.style.left, 12);
        assert.equal(badge.props.style.top, 0);
        assert.equal(badge.props.style.backgroundColor, colors.peachPrimary);
        assert.equal(badge.props.style.borderRadius, 0);
        assert.equal(badge.children[0].props.style.color, colors.white);
        assert.deepEqual(badge.children[0].children, ['이용 중']);
      } else {
        assert.equal(badge, undefined);
      }
    }
  }
});

test('ticket images, cutouts and bottom-right prices align on narrow and enlarged-text screens', async () => {
  for (const [width, fontScale, imageWidth] of [[320, 1, 96], [390, 1.5, 96], [390, 1, 120]]) {
    const screen = await subscriptionScreen('FREE', width, fontScale);
    const nodes = screen.nodes(screen.render());
    const images = nodes.filter(node => node.type === 'Image');
    const artworkDimensions = [[571, 576], [1167, 609], [1920, 609]];
    images.forEach((image, i) => {
      const [sourceWidth, visibleHeight] = artworkDimensions[i];
      assert.ok(Math.abs(image.props.style.width / sourceWidth * visibleHeight - imageWidth / 1920 * 609) < 0.001);
    });
    const details = nodes.filter(node => node.type === 'View' && node.props.style?.flex === 1 && node.props.style?.minWidth === 0);
    assert.equal(details.length, 3);
    for (const detail of details) {
      const description = detail.children[0];
      assert.equal(description.props.style.paddingLeft, 8);
      assert.equal(description.props.style.paddingTop, 8);
      assert.equal(description.children[0].props.style.flexDirection, 'row');
      assert.equal(description.children[1].props.style.backgroundColor, undefined);
      assert.equal(detail.children[1].props.style.alignSelf, 'flex-end');
    }
    const decorations = nodes.filter(node => node.props.pointerEvents === 'none');
    assert.equal(decorations.length, 3);
    for (const decoration of decorations) {
      assert.equal(decoration.props.importantForAccessibility, 'no-hide-descendants');
      const divider = decoration.children[0];
      assert.equal(decoration.children.length, 3);
      assert.equal(divider.props.style[1].left, imageWidth + 16);
      for (const cutout of decoration.children.slice(1)) {
        assert.equal(cutout.props.style[0].width, 16);
        assert.equal(cutout.props.style[0].borderRadius, 8);
        assert.equal(cutout.props.style[2].left + 8, divider.props.style[1].left);
      }
    }
  }
});
