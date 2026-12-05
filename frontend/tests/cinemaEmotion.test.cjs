const assert = require('node:assert/strict');
const test = require('node:test');
const fs = require('node:fs');
const path = require('node:path');
const ts = require('typescript');
const root = path.join(__dirname, '..');
function compile(file, requireModule) {
  const module = { exports: {} };
  const code = ts.transpileModule(fs.readFileSync(path.join(root, file), 'utf8'), {
    compilerOptions: { module: ts.ModuleKind.CommonJS, jsx: ts.JsxEmit.React, esModuleInterop: true },
  }).outputText;
  new Function('require', 'module', 'exports', code)(requireModule, module, module.exports);
  return module.exports;
}
const assets = compile('src/assets/cinemaCharacters.ts', file => path.resolve(root, 'src/assets', file));
function harness(keyboard = { visible: false, focused: false }, character = { id: '1', code: 'ayaa', name: '아야' }) {
  const slots = [];
  let cursor = 0;
  const React = {
    createElement: (type, props, ...children) => ({ type, props: props || {}, children }),
    useState: initial => { const i = cursor++; if (!(i in slots)) slots[i] = initial;
      return [slots[i], value => { slots[i] = typeof value === 'function' ? value(slots[i]) : value; }]; },
    useEffect: () => {},
  };
  const { CinemaChatView } = compile('src/components/chat/CinemaChatView.tsx', name => {
    if (name === 'react') return React;
    if (name === 'react-native') return { ...Object.fromEntries(['View', 'Image', 'Pressable', 'ScrollView', 'TouchableOpacity'].map(x => [x, x])),
      Keyboard: { isVisible: () => keyboard.visible, dismiss: () => {} },
      TextInput: { State: { currentlyFocusedInput: () => keyboard.focused ? {} : null } },
      StyleSheet: { create: value => value, absoluteFill: {} } };
    if (name === '../../assets/cinemaCharacters') return assets;
    if (name === '../../theme/colors') return { colors: {} };
    return new Proxy({}, { get: (_, key) => key });
  });
  return (messages, isLoading = false, textScale = 1) => {
    cursor = 0;
    return CinemaChatView({ character, user: { name: '팬' },
      messages, isLoading, textScale, onRetry() {}, onLongPress() {}, onPlayAudio() {} });
  };
}
function find(tree, predicate) {
  if (!tree || typeof tree !== 'object') return undefined;
  return predicate(tree) ? tree : tree.children?.flat(Infinity).map(child => find(child, predicate)).find(Boolean);
}
const portrait = tree => find(tree, node => node.type === 'CinemaCharacterPortrait').props;
const message = (id, emotion, sender = 'ai') => ({ id, emotion, sender, text: id, voiceState: 'none', status: 'sent' });

test('cinema uses its character preset background and color independently of chat room settings', () => {
  for (const code of ['ayaa', 'komi', 'niah']) {
    const preset = assets.getCinemaPresentation(code);
    const tree = harness(undefined, { id: code, code, name: code })([]);
    assert.equal(tree.props.style[1].backgroundColor, preset.backgroundColor);
    assert.equal(find(tree, node => node.type === 'Image').props.source, preset.roomBackground);
  }
  const external = harness(undefined, { id: '99', code: 'external', name: '새 캐릭터', themeColor: '#123456' })([]);
  assert.equal(external.props.style[1].backgroundColor, '#123456');
  assert.equal(find(external, node => node.type === 'Image'), undefined);
});

test('cinema dialogue preserves user and AI emoji content', () => {
  for (const sender of ['user', 'ai']) {
    const text = '안녕 💖 👨‍👩‍👧‍👦 👍🏽';
    const tree = harness()([{ ...message('10', 'happy', sender), text }]);
    const dialogue = find(tree, node => node.props.accessibilityLiveRegion === 'polite');
    assert.equal(dialogue.props.preserveEmoji, true);
    assert.deepEqual(dialogue.children, [text]);
  }
});

test('cinema scales both dialogue font size and line height for every speaker', () => {
  for (const textScale of [0.9, 1, 1.2]) {
    for (const sender of ['user', 'ai']) {
      const tree = harness()([message('10', 'happy', sender)], false, textScale);
      const dialogue = find(tree, node => node.props.accessibilityLiveRegion === 'polite');
      const style = Object.assign({}, ...dialogue.props.style);
      assert.equal(style.fontSize, 15 * textScale);
      assert.equal(style.lineHeight, 23 * textScale);
    }
  }
});

test('cinema passes each server emotion to the matching portrait and removes manual controls', () => {
  for (const [index, emotion] of assets.CINEMA_EXPRESSION_KEYS.entries()) {
    const tree = harness()([message('10', emotion)]);
    assert.equal(portrait(tree).expression, index);
    assert.equal(find(tree, node => String(node.props.accessibilityLabel).includes('표정')), undefined);
    assert.doesNotMatch(JSON.stringify(tree), /표정 수동 선택|표정 선택/);
  }
});

test('old-message navigation and updated metadata use the displayed message expression', () => {
  const render = harness();
  const messages = [message('10', 'happy'), message('11', 'worried')];
  let tree = render(messages);
  assert.equal(portrait(tree).expression, 3);
  find(tree, node => node.props.accessibilityLabel === '이전 대사').props.onPress();
  assert.equal(portrait(render(messages)).expression, 1);
  messages[0] = message('10', 'shy');
  assert.equal(portrait(render(messages)).expression, 2);
});

test('neutral is used when no valid sent AI emotion exists', () => {
  assert.equal(portrait(harness()([])).expression, 0);
  for (const emotion of [undefined, null, 'unknown']) {
    assert.equal(portrait(harness()([message('10', emotion)])).expression, 0);
  }
  assert.equal(portrait(harness()([message('10', 'happy', 'user')])).expression, 0);
});

test('reply waiting and user messages retain the previous sent AI emotion', () => {
  const render = harness();
  const messages = [message('10', 'happy')];
  assert.equal(portrait(render(messages)).expression, 1);
  assert.equal(portrait(render(messages, true)).expression, 1);
  messages.push(message('11', 'worried', 'user'));
  assert.equal(portrait(render(messages, true)).expression, 1);
  messages.push(message('12', 'worried'));
  assert.equal(portrait(render(messages)).expression, 3);
});

test('missing and unknown emotions retain the last valid emotion but explicit neutral resets it', () => {
  for (const emotion of [undefined, null, 'unknown']) {
    assert.equal(portrait(harness()([message('10', 'happy'), message('11', emotion)])).expression, 1);
  }
  assert.equal(portrait(harness()([message('10', 'happy'), message('11', 'neutral')])).expression, 0);
});

test('unsent AI messages do not replace the last completed expression', () => {
  for (const status of ['sending', 'failed']) {
    const messages = [message('10', 'happy'), { ...message('11', 'worried'), status }];
    assert.equal(portrait(harness()(messages, true)).expression, 1);
  }
});

test('history navigation never borrows a future emotion and a new reply returns to latest', () => {
  const render = harness();
  const messages = [message('10', undefined), message('11', 'happy')];
  let tree = render(messages);
  find(tree, node => node.props.accessibilityLabel === '이전 대사').props.onPress();
  assert.equal(portrait(render(messages)).expression, 0);
  messages.push(message('12', 'worried'));
  assert.equal(portrait(render(messages)).expression, 3);
});

test('keyboard resize keeps backdrop framing while dialogue uses the available height', () => {
  const keyboard = { visible: false, focused: false };
  const render = harness(keyboard);
  const messages = [message('10', 'happy')];
  const layout = (width, height) => {
    render(messages).props.onLayout({ nativeEvent: { layout: { width, height } } });
    return render(messages);
  };
  const backdrop = tree => Object.assign({}, ...tree.children[0].props.style);
  const fade = tree => find(tree, node => node.type === 'CinemaSceneFade').props;
  const dialogue = tree => find(tree, node => node.type === 'ScrollView').props.style;

  let tree = layout(400, 600);
  assert.equal(backdrop(tree).height, 600);
  assert.equal(dialogue(tree).maxHeight, 108);

  // Android can resize before keyboardDidShow; focus already exists at that point.
  keyboard.focused = true;
  tree = layout(400, 300);
  assert.equal(backdrop(tree).height, 600);
  assert.equal(fade(tree).height, 600);
  assert.equal(dialogue(tree).maxHeight, 54);

  // Keep framing through keyboard height changes and blur during dismissal.
  keyboard.visible = true;
  keyboard.focused = false;
  tree = layout(400, 250);
  assert.equal(backdrop(tree).height, 600);

  keyboard.visible = false;
  tree = layout(400, 600);
  assert.equal(backdrop(tree).height, 600);
  tree = layout(400, 500);
  assert.equal(backdrop(tree).height, 500);
  tree = layout(320, 480);
  assert.equal(backdrop(tree).height, 480);
  assert.equal(fade(tree).width, 320);
});

function portraitHarness(characterId) {
  const slots = [];
  let cursor = 0;
  const React = {
    createElement: (type, props, ...children) => ({ type, props: props || {}, children }),
    useState: initial => {
      const index = cursor++;
      if (!(index in slots)) slots[index] = initial;
      return [slots[index], value => { slots[index] = value; }];
    },
    useRef: initial => ({ current: initial }),
    useEffect() {},
  };
  class AnimatedValue {
    interpolate(config) { return config; }
  }
  const { CinemaCharacterPortrait } = compile('src/components/chat/CinemaCharacterPortrait.tsx', name => {
    if (name === 'react') return React;
    if (name === 'react-native') return {
      View: 'View', Image: { resolveAssetSource: source => {
        const png = fs.readFileSync(source);
        return { width: png.readUInt32BE(16), height: png.readUInt32BE(20) };
      } },
      Animated: { Value: AnimatedValue, View: 'AnimatedPortrait' },
      AppState: { currentState: 'active' }, AccessibilityInfo: {}, Easing: {},
      StyleSheet: { create: value => value, absoluteFill: {} },
    };
    if (name === '@react-navigation/native') return { useIsFocused: () => true };
    if (name.endsWith('/cinemaCharacters')) return assets;
    if (name.endsWith('/cinemaFaceMotion')) return { getCinemaFaceMotion: () => ({}) };
    if (name === './SpriteFacePortrait') return { SpriteFacePortrait: 'SpriteFacePortrait' };
    throw new Error(name);
  });
  return (width, height, expression) => {
    const render = () => {
      cursor = 0;
      const component = CinemaCharacterPortrait({ characterId, characterName: characterId, expression });
      return component.type(component.props);
    };
    render().props.onLayout({ nativeEvent: { layout: { width, height } } });
    return find(render(), node => node.type === 'AnimatedPortrait').props.style;
  };
}

test('cinema portraits fit the frame and align to the bottom with extra space above on tall screens', () => {
  for (const characterId of ['ayaa', 'komi', 'niah']) {
    const render = portraitHarness(characterId);
    const motion = assets.getCinemaPresentation(characterId).motion;
    for (const expression of assets.CINEMA_EXPRESSION_KEYS.keys()) {
      for (const [width, height] of [[320, 420], [390, 540], [400, 720], [430, 900], [800, 300]]) {
        const style = render(width, height, expression);
        const rise = Math.max(...style.transform[0].translateY.outputRange.map(value => -value));
        assert.ok(style.top - rise >= 0, `${characterId}: head stays visible while breathing`);
        assert.ok(Math.abs(style.top + style.height - height) < 0.001, `${characterId}: bottom stays aligned`);
        assert.ok(style.left >= -0.001);
        assert.ok(style.left + style.width <= width + 0.001);
        assert.ok(Math.abs(style.width / style.height - 1024 / 1536) < 0.0001);
        assert.ok(style.top >= motion.rise);
      }
      const tall = render(400, 720, expression);
      const taller = render(400, 900, expression);
      assert.equal(taller.height, tall.height);
      assert.equal(taller.width, tall.width);
      assert.equal(taller.top - tall.top, 180);
    }
  }
});
