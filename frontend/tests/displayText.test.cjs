const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const test = require('node:test');
const ts = require('typescript');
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
const display = load('src/utils/displayText.ts');
test('status bar backgrounds follow every screen and restore icon contrast on navigation', () => {
  const React = require('react');
  const { createServices } = require('./helpers/loadServices.cjs');
  const { colors } = createServices().load('src/theme/colors.ts');
  const slots = [];
  let index = 0;
  let top = 24;
  const app = { isAuthenticated: true, isRestoringSession: false, characters: [{}], charactersLoading: false };
  const imports = {
    react: {
      ...React,
      useCallback: callback => callback,
      useEffect: () => {},
      useState(initial) {
        const slot = index++;
        if (!Object.hasOwn(slots, slot)) slots[slot] = initial;
        return [slots[slot], value => { slots[slot] = value; }];
      },
    },
    'react-native': { View: 'View', ActivityIndicator: 'Spinner', TouchableOpacity: 'Button', StyleSheet: { create: value => value } },
    'expo-status-bar': { StatusBar: 'StatusBar' },
    'expo-splash-screen': { preventAutoHideAsync: async () => {} },
    'react-native-safe-area-context': {
      SafeAreaProvider: 'SafeAreaProvider', SafeAreaView: 'SafeAreaView', useSafeAreaInsets: () => ({ top }),
    },
    './state/AppContext': { AppProvider: 'AppProvider', useApp: () => app },
    './state/NoticeContext': { NoticeProvider: 'NoticeProvider' },
    './services/pushService': { pushService: { listenForNotificationOpens: () => () => {} } },
    './theme/colors': { colors },
  };
  for (const [path, component] of [
    ['./components/common/AppText', 'Text'], ['./navigation/AppNavigator', 'AppNavigator'],
    ['./components/auth/AuthBrand', 'AuthBackground'], ['./screens/auth/StartupScreen', 'StartupScreen'],
    ['./components/common/NoticeHost', 'NoticeHost'],
  ]) imports[path] = { [component]: component };
  const { default: App } = load('src/App.tsx', imports);
  function nodes(node) {
    return React.isValidElement(node) ? [node, ...React.Children.toArray(node.props.children).flatMap(nodes)] : [];
  }
  const content = nodes(App()).find(node => typeof node.type === 'function').type;
  const render = () => { index = 0; return content(); };
  const find = type => nodes(render()).find(node => node.type === type);
  const strip = () => nodes(render()).find(node => node.props.pointerEvents === 'none');
  assert.equal(strip(), undefined);
  find('StartupScreen').props.onFinish();
  const backgrounds = {
    MainTabs: colors.background, CharactersTab: colors.background, CharacterList: colors.background,
    PeachGirls: colors.background, ChatTab: colors.background, MoreTab: colors.background,
    Subscription: colors.membershipBackground, SubscriptionCheckout: colors.membershipBackground,
    CharacterProfile: '#05080D', CharacterChannel: colors.backgroundTertiary,
    ChatRoom: colors.backgroundSecondary, ChatRoomSettings: colors.backgroundSecondary,
    Settings: colors.membershipBackground,
    CustomerSupport: colors.membershipBackground, PaymentHistory: colors.white,
    ProfileEdit: colors.white, Notices: colors.membershipBackground, PrivacyPolicy: colors.white,
  };
  for (const [route, color] of Object.entries(backgrounds)) {
    find('AppNavigator').props.onRouteChange(route);
    assert.equal(strip().props.style[1].backgroundColor, color, route);
    assert.equal(find('StatusBar').props.style, route === 'CharacterProfile' ? 'light' : 'dark');
    assert.deepEqual(find('SafeAreaView').props.edges, ['top', 'bottom']);
  }
  for (const inset of [0, 24, 44]) {
    top = inset;
    assert.equal(strip().props.style[1].height, inset);
    assert.equal(strip().props.pointerEvents, 'none');
  }
  app.isAuthenticated = false;
  find('AppNavigator').props.onRouteChange('Register');
  assert.equal(strip().props.style[1].backgroundColor, colors.background);
  find('AppNavigator').props.onRouteChange('Login');
  assert.equal(strip().props.style[1].backgroundColor, 'transparent');
  assert.ok(find('AuthBackground'));
  assert.equal(find('StatusBar').props.style, 'dark');
  find('AppNavigator').props.onRouteChange('PrivacyPolicy');
  assert.equal(strip().props.style[1].backgroundColor, colors.white);
  assert.equal(find('AuthBackground'), undefined);
});

test('display strips joined emoji, modifiers, flags, keycaps and decorative hearts', () => {
  assert.equal(display.withoutEmoji('안녕 👨‍👩‍👧‍👦 👍🏽 🇰🇷 1️⃣ ♡ 🎶!'), '안녕 !');
  assert.equal(display.withoutEmoji('테스트 🏃‍♀️💨 끝'), '테스트 끝');
  assert.equal(display.withoutEmoji('©️ ®️ ™️'), ' ');
});
test('ordinary text, numbers, copyright marks and line breaks survive', () => {
  const input = '1:1 대화 / 2026-10-27\n© PeachTalk ® ™ # *';
  assert.equal(display.withoutEmoji(input), input);
});

test('user names, artist names and chat titles share the list title font size', () => {
  const React = require('react');
  const { createServices } = require('./helpers/loadServices.cjs');
  const services = createServices();
  const typography = services.load('src/theme/typography.ts');
  const imports = {
    react: { ...React, useRef: current => ({ current }), useCallback: callback => callback },
    // This test renders typography only; focus/network effects are exercised separately.
    '@react-navigation/native': { useFocusEffect: () => {} },
    'react-native': { View: 'View', TouchableOpacity: 'Button', ScrollView: 'ScrollView', StyleSheet: { create: styles => styles, hairlineWidth: 0.5 } },
    '../../theme/colors': services.load('src/theme/colors.ts'),
    '../../theme/spacing': services.load('src/theme/spacing.ts'),
    '../../theme/typography': typography,
    './AppText': { Text: 'Text' },
    './Avatar': { Avatar: 'Avatar' },
    './Icon': { Icon: 'Icon' },
    '../../components/common/AppText': { Text: 'Text' },
    '../../components/common/Avatar': { Avatar: 'Avatar' },
    '../../components/common/Icon': { Icon: 'Icon' },
    '../../components/common/AppHeader': { AppHeader: 'Header' },
    '../../components/common/CharacterRow': { CharacterRow: 'CharacterRow' },
    '../../state/AppContext': { useApp: () => ({ user: { name: '테스트유저', statusMessage: '소개 메시지' }, characters: [] }) },
    '../../navigation/NavigationContext': { useNavigation: () => ({ navigate() {} }) },
  };
  function findNode(node, predicate) {
    if (!React.isValidElement(node)) return undefined;
    if (predicate(node)) return node;
    return React.Children.toArray(node.props.children).map(child => findNode(child, predicate)).find(Boolean);
  }
  const findText = (node, text) => findNode(node, child => child.type === 'Text' && child.props.children === text);
  const { CharacterListScreen } = load('src/screens/characters/CharacterListScreen.tsx', imports);
  const { MoreScreen } = load('src/screens/more/MoreScreen.tsx', imports);
  const { CharacterRow } = load('src/components/common/CharacterRow.tsx', imports);
  const { ChatListItem } = load('src/components/common/ChatListItem.tsx', imports);
  const { AppHeader } = load('src/components/common/AppHeader.tsx', imports);
  const character = { name: '코미', englishName: 'KOMI', shortBio: '조용하지만 음악으로 마음을 전해요.', initialMessage: '반가워요' };
  const list = CharacterListScreen();
  const profileCard = findNode(list, node => node.props.accessibilityLabel === '마이페이지 열기');
  assert.equal(profileCard.props.style.borderBottomWidth, 0.5);
  assert.equal(profileCard.props.style.borderBottomColor, imports['../../theme/colors'].colors.borderLight);
  const more = MoreScreen();
  assert.equal(more.props.style.backgroundColor, imports['../../theme/colors'].colors.white);
  assert.equal(findNode(more, node => node.type === 'ScrollView').props.contentContainerStyle.backgroundColor,
    imports['../../theme/colors'].colors.white);
  const moreProfile = findNode(more, node => node.type === 'View' && React.Children.toArray(node.props.children)
    .some(child => child.props?.accessibilityLabel === '마이페이지 열기'));
  assert.equal(moreProfile.props.style.borderBottomWidth, undefined);
  assert.equal(moreProfile.props.style.backgroundColor, imports['../../theme/colors'].colors.background);
  const moreMenu = findNode(more, node => node.type === 'View' && React.Children.toArray(node.props.children)
    .some(child => child.props?.accessibilityLabel === '마이페이지'));
  assert.equal(moreMenu.props.style.borderTopWidth, undefined);
  assert.equal(moreMenu.props.style.gap, moreMenu.props.style.paddingVertical);
  const row = CharacterRow({ character, onPress() {} });
  const chat = ChatListItem({ character, roomName: '코미와의 대화방', onPress() {}, onProfilePress() {} });
  const labels = [
    findText(list, '테스트유저'), findText(list, '아티스트'),
    findText(more, '테스트유저'), findText(row, '코미'),
    findText(chat, '코미와의 대화방'),
    findText(AppHeader({ title: '목록' }), '목록'),
    findText(AppHeader({ title: '코미와의 대화방', compact: true }), '코미와의 대화방'),
  ];
  for (const label of labels) {
    assert.ok(label);
    const style = Array.isArray(label.props.style) ? Object.assign({}, ...label.props.style) : label.props.style;
    assert.equal(style.fontSize, typography.fontSize.title);
    assert.notEqual(label.props.allowFontScaling, false);
  }
  assert.equal(findText(row, 'KOMI').props.style.fontSize, findText(row, character.shortBio).props.style.fontSize);
  for (const label of [findText(row, 'KOMI'), findText(row, character.shortBio), findText(list, '소개 메시지'),
    findText(chat, '반가워요'), findText(chat, '오늘')]) {
    assert.equal(label.props.style.fontSize, typography.fontSize.sm);
    assert.notEqual(label.props.allowFontScaling, false);
  }
  for (const tree of [list, row, chat]) {
    assert.equal(findNode(tree, node => node.type === 'Avatar').props.size, 64);
  }
});
test('shared Text filters server strings and accessibility text without changing originals', () => {
  const React = require('react');
  const { Text } = load('src/components/common/AppText.tsx', {
    react: React, 'react-native': { Text: 'NativeText' }, '../../utils/displayText': display,
  });
  const original = '반가워요 🎵';
  const nested = React.createElement(Text, null, '다음 대사 💖');
  const tree = Text.render({ children: [original, 3, nested], accessibilityLabel: original, selectable: true }, null);
  assert.equal(tree.props.children[0], '반가워요 ');
  assert.equal(tree.props.children[1], 3);
  assert.equal(tree.props.children[2].type, Text);
  assert.equal(tree.props.accessibilityLabel, '반가워요 ');
  assert.equal(tree.props.selectable, true);
  assert.equal(original, '반가워요 🎵');
});

test('confirmation dialogs support pink text actions while preserving the default buttons', () => {
  const React = require('react');
  const { createServices } = require('./helpers/loadServices.cjs');
  const services = createServices();
  const { ConfirmDialog } = load('src/components/common/ConfirmDialog.tsx', {
    react: React,
    'react-native': { Modal: 'Modal', View: 'View', StyleSheet: { create: styles => styles } },
    './AppText': { Text: 'Text' }, './PrimaryButton': { PrimaryButton: 'PrimaryButton' },
    '../../theme/colors': services.load('src/theme/colors.ts'),
    '../../theme/spacing': services.load('src/theme/spacing.ts'),
    '../../theme/typography': services.load('src/theme/typography.ts'),
  });
  const flatten = style => Array.isArray(style) ? Object.assign({}, ...style.filter(Boolean)) : style;
  for (const textButtons of [false, true]) {
    const events = [];
    const cancel = () => events.push('cancel');
    const tree = ConfirmDialog({ visible: true, title: '편집 나가기', message: '나가시겠습니까?',
      textButtons, onCancel: cancel, onConfirm: () => events.push('confirm') });
    assert.equal(tree.props.onRequestClose, cancel);
    const dialog = tree.props.children.props.children;
    const [title, message, footer] = React.Children.toArray(dialog.props.children);
    assert.equal(flatten(title.props.style).textAlign, textButtons ? 'left' : 'center');
    assert.equal(flatten(message.props.style).textAlign, textButtons ? 'left' : 'center');
    const buttons = React.Children.toArray(footer.props.children);
    assert.equal(buttons.length, 2);
    if (textButtons) {
      assert.equal(flatten(footer.props.style).justifyContent, 'flex-end');
      for (const button of buttons) {
        assert.equal(button.props.style.backgroundColor, 'transparent');
        assert.equal(button.props.style.borderWidth, 0);
        assert.equal(button.props.textStyle.color, '#F45B98');
      }
    } else {
      assert.equal(buttons[0].props.variant, 'secondary');
      assert.equal(buttons[1].props.variant, 'primary');
    }
    buttons[0].props.onPress();
    buttons[1].props.onPress();
    assert.deepEqual(events, ['cancel', 'confirm']);
  }
});

test('message Text preserves emoji sequences, whitespace and accessibility text', () => {
  const React = require('react');
  const { Text } = load('src/components/common/AppText.tsx', {
    react: React, 'react-native': { Text: 'NativeText' }, '../../utils/displayText': display,
  });
  const original = '안녕  👨‍👩‍👧‍👦 👍🏽 🇰🇷 1️⃣\n💖🎵';
  const tree = Text.render({ children: original, accessibilityLabel: original, preserveEmoji: true }, null);
  assert.equal(tree.props.children, original);
  assert.equal(tree.props.accessibilityLabel, original);
  assert.equal(Object.hasOwn(tree.props, 'preserveEmoji'), false);
});

test('user and AI message bubbles preserve content and avoid additional shrinking beside timestamps', () => {
  const React = require('react');
  const { createServices } = require('./helpers/loadServices.cjs');
  const services = createServices();
  let windowWidth = 390;
  const { Text } = load('src/components/common/AppText.tsx', {
    react: React, 'react-native': { Text: 'NativeText' }, '../../utils/displayText': display,
  });
  const { MessageBubble } = load('src/components/common/MessageBubble.tsx', {
    react: React,
    './AppText': { Text },
    'react-native': { View: 'View', TouchableOpacity: 'Button', StyleSheet: { create: styles => styles },
      useWindowDimensions: () => ({ width: windowWidth }) },
    '../../theme/colors': services.load('src/theme/colors.ts'),
    '../../theme/spacing': services.load('src/theme/spacing.ts'),
    '../../theme/typography': services.load('src/theme/typography.ts'),
    '../chat/ReplyPendingIndicator': { ReplyPendingIndicator: 'Pending' },
    '../chat/EventNotice': { EventNoticeBadge: 'EventNoticeBadge', EventLinkButton: 'EventLinkButton' },
    './Avatar': { Avatar: 'Avatar' },
    './Icon': { Icon: 'Icon' },
  });
  function messageText(node) {
    if (!React.isValidElement(node)) return undefined;
    if (node.type === Text && node.props.preserveEmoji) return Text.render(node.props, null).props.children;
    return React.Children.toArray(node.props.children).map(messageText).find(value => value !== undefined);
  }
  function find(node, predicate) {
    if (!React.isValidElement(node)) return undefined;
    if (predicate(node)) return node;
    return React.Children.toArray(node.props.children).map(child => find(child, predicate)).find(Boolean);
  }
  for (const sender of ['user', 'ai']) {
    for (const text of ['불고기', '오늘은 불고기를 먹고 싶어', '😀💖👍🏽🇰🇷1️⃣👨‍👩‍👧‍👦', '반가워요  🎵\n오늘도 좋아요 💖']) {
      for (const width of [320, 390, 768]) {
        for (const textScale of [0.9, 1, 1.2]) {
          windowWidth = width;
          const tree = MessageBubble({
            textScale,
            character: { id: '1', name: '캐릭터' },
            message: { id: '1', sender, text, status: 'sent', voiceState: 'none', createdAt: '2026-11-06T00:00:00Z' },
          });
          assert.equal(messageText(tree), text);
          const content = find(tree, node => node.type === Text && node.props.preserveEmoji);
          assert.equal(content.props.textBreakStrategy, 'highQuality');
          assert.equal(content.props.lineBreakStrategyIOS, 'hangul-word');
          const textStyle = Object.assign({}, ...content.props.style);
          assert.equal(textStyle.fontSize, 15 * textScale);
          assert.equal(textStyle.lineHeight, 24 * textScale);
          const bubble = find(tree, node => node.type === 'Button' && node.props.delayLongPress === 300);
          const bubbleStyle = Object.assign({}, ...bubble.props.style.filter(Boolean));
          assert.equal(bubbleStyle.flexShrink, 0);
          assert.ok(bubbleStyle.maxWidth <= width - 122);
        }
      }
    }
  }

  // 캐릭터 이벤트 공지 (S15P31C109-419): 말풍선 위 공지 표시·분홍 테두리·링크 버튼, 음성 버튼 없음
  const base = { id: '9', sender: 'ai', text: '새 MV 나왔어!', status: 'sent', voiceState: 'none', createdAt: '2026-11-06T00:00:00Z' };
  const render = (message) => MessageBubble({ character: { id: '1', name: '캐릭터' }, message, onPlayAudio: () => {} });
  const byType = type => node => node.type === type;
  const normal = render(base);
  assert.equal(find(normal, byType('EventNoticeBadge')), undefined);
  assert.equal(find(normal, byType('EventLinkButton')), undefined);
  const isVoiceButton = node => typeof node.type === 'function' && node.type.name === 'VoiceButton';
  assert.ok(find(normal, isVoiceButton));

  const event = { link: { url: 'https://example.com/mv', label: 'MV 보기' } };
  const notice = render({ ...base, event });
  assert.ok(find(notice, byType('EventNoticeBadge')));
  assert.deepEqual(find(notice, byType('EventLinkButton')).props.event, event);
  assert.equal(find(notice, isVoiceButton), undefined);
  const noticeBubble = find(notice, node => node.type === 'Button' && node.props.delayLongPress === 300);
  // 공지 말풍선은 분홍 테두리, 링크 버튼은 말풍선 안 본문 아래
  assert.equal(Object.assign({}, ...noticeBubble.props.style.filter(Boolean)).borderColor, '#FAC5DC');
  assert.ok(find(noticeBubble, byType('EventLinkButton')));
  assert.equal(messageText(notice), '새 MV 나왔어!');

  // 사용자 메시지·답변 대기 말풍선에는 공지 표시를 붙이지 않는다
  assert.equal(find(render({ ...base, sender: 'user', event }), byType('EventNoticeBadge')), undefined);
  assert.equal(find(MessageBubble({ character: { id: '1', name: '캐릭터' }, message: { ...base, event }, isPending: true }),
    byType('EventNoticeBadge')), undefined);
});
