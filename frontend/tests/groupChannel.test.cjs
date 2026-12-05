const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const test = require('node:test');
const ts = require('typescript');
const { createServices } = require('./helpers/loadServices.cjs');

function groupChannel(width = 390, fontScale = 1, characters = [
  { id: '42', name: '코미', englishName: 'KOMI', themeColor: '#F6C6D9', profileImageUrl: 'https://example.test/komi.png' },
]) {
  const slots = [];
  let index = 0;
  const navigation = [], links = [];
  const keyboard = { dismissed: 0, dismiss() { this.dismissed++; } };
  const user = { name: '테스트 사용자', avatarImageUri: 'https://example.test/user.png' };
  const React = {
    createElement: (type, props, ...children) => ({ type, props: props || {}, children }),
    useRef(initial) {
      const position = index++;
      if (!(position in slots)) slots[position] = { current: initial };
      return slots[position];
    },
    useState(initial) {
      const position = index++;
      if (!(position in slots)) slots[position] = initial;
      return [slots[position], value => { slots[position] = typeof value === 'function' ? value(slots[position]) : value; }];
    },
  };
  const native = {
    Image: 'Image', ImageBackground: 'Banner', ScrollView: 'ScrollView', TouchableOpacity: 'Button', View: 'View',
    TextInput: 'TextInput', Keyboard: keyboard, Modal: 'Modal',
    StyleSheet: { create: styles => styles, absoluteFill: {} },
    Linking: { openURL: async url => { links.push(url); } },
    useWindowDimensions: () => ({ width, height: 844, fontScale }),
  };
  const source = fs.readFileSync(path.join(__dirname, '../src/screens/group/PeachGirlsScreen.tsx'), 'utf8');
  const code = ts.transpileModule(source, { compilerOptions: {
    module: ts.ModuleKind.CommonJS, jsx: ts.JsxEmit.React, esModuleInterop: true,
  } }).outputText;
  const module = { exports: {} };
  new Function('require', 'module', 'exports', code)(name => {
    if (name === 'react') return React;
    if (name === 'react-native') return native;
    if (name === 'react-native-safe-area-context') return { useSafeAreaInsets: () => ({ top: 24, bottom: 20 }) };
    if (name === 'react-native-svg') return { __esModule: true, default: 'Svg', Circle: 'Circle', Path: 'Path', Rect: 'Rect' };
    if (name === 'lucide-react-native') return { Heart: 'Heart' };
    if (name === '@react-navigation/native') return { useNavigation: () => ({
      goBack: () => navigation.push(['back']), popTo: route => navigation.push([route]),
    }) };
    if (name.endsWith('/NavigationContext')) return { useNavigation: () => ({ navigate: (...args) => navigation.push(args) }) };
    if (name.endsWith('/AppContext')) return { useApp: () => ({ user, characters }) };
    if (name.endsWith('/colors')) return { colors: { peachPrimary: '#F45B98', white: '#FFFFFF' } };
    if (name.endsWith('/typography')) return { fontSize: { title: 18 } };
    if (name.endsWith('/noticeStore')) return { showNotice() {} };
    if (name.endsWith('/groupChannels')) return createServices().load('src/content/groupChannels.ts');
    if (name.endsWith('peachtalk-welcome.png')) return 'welcome-photo';
    if (name.endsWith('peach-girls-logo.png')) return 'group-logo';
    if (name.endsWith('platforms/bugs.png')) return 'bugs-logo';
    if (name.endsWith('.png')) return 'group-banner';
    const component = name.split('/').pop();
    return { [component === 'AppText' ? 'Text' : component]: component };
  }, module, module.exports);
  const render = () => { index = 0; return module.exports.PeachGirlsScreen(); };
  function all(node) {
    if (!node || typeof node !== 'object') return [];
    return [node, ...node.children.flat(Infinity).flatMap(all)];
  }
  const find = predicate => all(render()).find(predicate);
  const tab = label => find(node => node.props.accessibilityRole === 'tab' && node.props.accessibilityLabel === label);
  return { render, find, findAll: predicate => all(render()).filter(predicate), tab, navigation, links, keyboard, user };
}

test('group banner is immediately followed by horizontal tabs and artist details with responsive members', async () => {
  const screen = groupChannel();
  const scroll = screen.find(node => node.type === 'ScrollView');
  assert.equal(scroll.children[0].type, 'Banner');
  const logo = scroll.children[0].children[1];
  assert.equal(logo.type, 'Image');
  assert.equal(logo.props.accessibilityLabel, '피치걸스 로고');
  assert.equal(logo.props.source, 'group-logo');
  assert.equal(logo.props.resizeMode, 'contain');
  const logoFile = fs.readFileSync(path.join(__dirname, '../assets/group/peach-girls-logo.png'));
  assert.equal(logoFile[25], 6, 'the wordmark PNG supports alpha transparency');
  assert.equal(logo.props.style.width, 132);
  assert.equal(logo.props.style.height, 100);
  assert.equal(screen.find(node => node.type === 'AppHeader').props.title, '피치걸스');
  const tabs = scroll.children[1];
  assert.equal(tabs.props.accessibilityRole, 'tablist');
  assert.equal(tabs.props.style.flexDirection, 'row');
  const track = tabs.children[0];
  assert.equal(track.type, 'ScrollView');
  assert.equal(track.props.horizontal, true);
  assert.equal(track.props.contentContainerStyle.flexDirection, 'row');
  assert.deepEqual(track.children.flat().map(node => node.props.accessibilityLabel), ['Artist', 'Video', 'Media']);
  assert.equal(scroll.props.stickyHeaderIndices, undefined);
  assert.equal(screen.tab('Artist').props.accessibilityState.selected, true);
  assert.equal(screen.find(node => node.children.includes('멤버 목록 보기')), undefined);
  for (const text of ['상세정보', '데뷔', '2025.12.01', '데뷔곡', '유형', '그룹', '소속사', '피치파이브', '멤버']) {
    assert.ok(screen.find(node => node.children.includes(text)), text);
  }
  assert.equal(screen.find(node => node.children.includes('크레딧')), undefined);
  assert.equal(screen.find(node => node.children.includes('발매곡 4')), undefined);
  assert.equal(screen.find(node => node.props.accessibilityLabel === '그룹 소개 전체보기'), undefined);
  assert.equal(screen.find(node => node.children.includes('피치걸스를 소개합니다')), undefined);
  assert.ok(screen.find(node => node.children.includes('음악으로 마음을 전하는 17살 3인조 걸그룹, 피치걸스.')));
  assert.ok(screen.find(node => node.children.includes('우정과 꿈을 나누며 함께 성장해요.')));
  assert.equal(screen.find(node => node.props.accessibilityLabel === '데뷔곡 영상 보기'), undefined);
  const debutLink = screen.find(node => node.props.accessibilityLabel === '유튜브에서 데뷔곡 보기');
  const debutRow = screen.find(node => node.type === 'View' && node.children.some(child => child?.children?.includes('데뷔곡')));
  assert.equal(debutRow.props.style.alignItems, 'center');
  assert.equal(debutRow.children[1].props.style.alignItems, 'center');
  assert.equal(debutLink.props.style.minHeight, undefined);
  assert.equal(debutLink.props.style.paddingVertical, undefined);
  assert.deepEqual(debutLink.props.hitSlop, { top: 11, bottom: 11 });
  const details = screen.find(node => node.type === 'View' && node.children.flat().some(child =>
    child?.children?.some(grandchild => grandchild?.children?.includes('데뷔곡'))));
  assert.equal(details.props.style.gap, 16);
  assert.equal(screen.find(node => node.type === 'AppText' && node.children.includes('피치걸스')), undefined);
  assert.ok(debutLink.children[0].children.includes('기억해 모두, 반짝거릴 내일을'));
  assert.equal(debutLink.children[1].props.name, 'link');
  assert.equal(debutLink.children[1].props.size, debutLink.children[0].props.style.fontSize);
  assert.equal(screen.find(node => node.props.accessibilityLabel === '멜론에서 데뷔곡 앨범 보기'), undefined);
  await debutLink.props.onPress();
  assert.equal(screen.links.at(-1), 'https://youtu.be/R0tFd4w6ios?si=wfuSg0-fNxa8hcd4');
  const enlargedScreen = groupChannel(390, 2);
  const enlargedLink = enlargedScreen.find(node => node.props.accessibilityLabel === '유튜브에서 데뷔곡 보기');
  assert.equal(enlargedLink.children[1].props.size, enlargedLink.children[0].props.style.fontSize * 2);
  assert.equal(screen.find(node => node.children.includes('코미(KOMI)')).props.style.fontSize, 18);
  for (const width of [320, 390, 768]) {
    const responsive = groupChannel(width);
    const avatar = responsive.find(node => node.type === 'Avatar' && node.props.name === '코미');
    assert.ok(avatar.props.size <= 112);
    assert.ok(avatar.props.size * 3 + 24 <= width - 44);
    assert.equal(avatar.props.imageUrl, 'https://example.test/komi.png');
  }
  screen.find(node => node.props.accessibilityLabel === '코미 프로필 보기').props.onPress();
  assert.deepEqual(screen.navigation, [['CharacterProfile', { characterId: '42' }]]);
});

test('tabs switch between artists, video and media while keeping links and comments functional', async () => {
  const screen = groupChannel();
  screen.tab('Video').props.onPress();
  assert.equal(screen.tab('Video').props.accessibilityState.selected, true);
  assert.equal(screen.tab('Artist').props.accessibilityState.selected, false);
  assert.equal(screen.find(node => node.props.accessibilityLabel === '코미 프로필 보기'), undefined);
  const videos = screen.findAll(node => node.props.accessibilityRole === 'link' && node.props.accessibilityLabel.endsWith('영상 보기'));
  assert.equal(videos.length, 11);
  assert.equal(new Set(videos.map(node => node.props.key)).size, 11);
  assert.equal(screen.find(node => node.children.includes('YouTube')), undefined);
  const thumbnail = screen.find(node => node.type === 'View' && node.children[0]?.type === 'Image');
  const youtubeBadge = thumbnail.children[1];
  assert.equal(youtubeBadge.children.length, 1);
  assert.equal(youtubeBadge.children[0].props.brand, 'YouTube');
  assert.equal(youtubeBadge.props.style.position, 'absolute');
  assert.equal(youtubeBadge.props.style.bottom, 8);
  assert.equal(youtubeBadge.props.style.right, 8);
  assert.equal(youtubeBadge.props.style.backgroundColor, undefined);
  assert.equal(youtubeBadge.props.pointerEvents, 'none');
  assert.equal(screen.find(node => node.children.includes('YouTube에서 영상 보기')), undefined);
  for (const video of videos) {
    const thumbnail = video.children[0].children[0];
    assert.equal(video.children[0].props.style.aspectRatio, 16 / 9);
    assert.equal(thumbnail.props.source.uri, `https://i.ytimg.com/vi/${video.props.key}/maxresdefault.jpg`);
    await video.props.onPress();
    assert.equal(screen.links.at(-1), `https://www.youtube.com/watch?v=${video.props.key}`);
  }
  assert.equal(screen.links[0], 'https://www.youtube.com/watch?v=szWLX0z7eDk');
  screen.tab('Media').props.onPress();
  assert.equal(screen.tab('Media').props.accessibilityState.selected, true);
  const media = screen.find(node => node.type === 'View' && Array.isArray(node.props.style) && node.children.some(child => child?.props?.style?.flexWrap === 'nowrap'));
  assert.equal(Object.assign({}, ...media.props.style).paddingTop, 12);
  const postsTitle = screen.find(node => node.children.includes('게시글'));
  assert.equal(Object.assign({}, ...postsTitle.props.style).marginTop, 12);
  assert.equal(screen.find(node => node.children.includes('피치걸스 채널')), undefined);
  const socialRow = screen.find(node => node.props.style?.flexWrap === 'nowrap');
  assert.equal(socialRow.props.style.flexDirection, 'row');
  assert.equal(socialRow.props.style.gap, 4);
  assert.equal(socialRow.children.flat().length, 5);
  for (const label of ['YouTube 열기', 'Instagram 열기', 'Melon 열기', 'Bugs 열기', 'Apple Music 열기']) {
    const button = screen.find(node => node.props.accessibilityLabel === label);
    const style = button.props.style;
    assert.equal(style.backgroundColor, undefined);
    assert.equal(style.borderWidth, undefined);
    assert.equal(style.borderColor, undefined);
    assert.equal(style.flex, 1);
    assert.equal(style.minWidth, 0);
    assert.equal(button.children.length, 1);
    assert.equal(button.children[0].props.brand, label.replace(' 열기', ''));
    assert.equal(button.children[0].props.size, 28);
  }
  await screen.find(node => node.props.accessibilityLabel === 'YouTube 열기').props.onPress();
  assert.ok(screen.links.at(-1).startsWith('https://youtube.com/@peach_girls'));
  const melon = screen.find(node => node.props.accessibilityLabel === 'Melon 열기');
  assert.equal(melon.children[0].props.brand, 'Melon');
  await melon.props.onPress();
  assert.equal(screen.links.at(-1), 'https://m2.melon.com/artist/detail.htm?artistId=4711052');
  for (const [label, url] of [
    ['Bugs 열기', 'https://music.bugs.co.kr/artist/20249183'],
    ['Apple Music 열기', 'https://music.apple.com/kr/artist/%ED%94%BC%EC%B9%98%EA%B1%B8%EC%8A%A4/1854698484'],
  ]) {
    await screen.find(node => node.props.accessibilityLabel === label).props.onPress();
    assert.equal(screen.links.at(-1), url);
  }
  screen.find(node => node.props.accessibilityState?.expanded === false).props.onPress();
  assert.ok(screen.find(node => node.props.accessibilityState?.expanded === true));
  screen.tab('Artist').props.onPress();
  assert.ok(screen.find(node => node.props.accessibilityLabel === '코미 프로필 보기'));
});

test('member lists stay on one horizontally scrollable row as the group grows', () => {
  for (const width of [320, 390, 768]) {
    for (const count of [0, 1, 3, 8]) {
      const characters = Array.from({ length: count }, (_, index) => ({
        id: String(index + 1), name: `멤버${index + 1}`, englishName: `Member${index + 1}`,
        themeColor: '#F6C6D9', profileImageUrl: `https://example.test/member-${index + 1}.png`,
      }));
      const screen = groupChannel(width, 1, characters);
      const members = screen.find(node => node.props.accessibilityLabel === '멤버 목록');
      assert.equal(members.type, 'ScrollView');
      assert.equal(members.props.horizontal, true);
      assert.equal(members.props.contentContainerStyle.flexDirection, 'row');
      assert.equal(members.props.contentContainerStyle.flexWrap, undefined);
      const buttons = members.children.flat();
      assert.equal(buttons.length, count);
      for (const button of buttons) {
        assert.equal(button.props.style[0].flexShrink, 0);
        assert.equal(button.props.style[1].width, button.children[0].props.size);
      }
      if (count > 0) {
        buttons.at(-1).props.onPress();
        assert.deepEqual(screen.navigation.at(-1), ['CharacterProfile', { characterId: String(count) }]);
      }
    }
  }
});

test('member list shows only peach girls group characters, or everyone when the server sends no group', () => {
  const member = (id, groupCode) => ({ id, name: `멤버${id}`, englishName: '', themeColor: '#F6C6D9', groupCode });
  const ids = characters => groupChannel(390, 1, characters)
    .find(node => node.props.accessibilityLabel === '멤버 목록').children.flat().map(button => button.props.key);
  assert.deepEqual(ids([member('1', 'peachgirls'), member('2', 'other-ip'), member('3', 'peachgirls')]), ['1', '3']);
  assert.deepEqual(ids([member('1'), member('2')]), ['1', '2']);
});

test('five logo-only media links share one row across screen widths and font settings', () => {
  for (const width of [320, 360, 390, 430, 768]) {
    for (const fontScale of [1, 2]) {
      const screen = groupChannel(width, fontScale);
      screen.tab('Media').props.onPress();
      const socialRow = screen.find(node => node.props.style?.flexWrap === 'nowrap');
      const buttons = socialRow.children.flat();
      assert.equal(buttons.length, 5);
      const buttonWidth = (width - 44 - socialRow.props.style.gap * 4) / 5;
      assert.ok(buttonWidth >= 44);
      for (const button of buttons) {
        const style = button.props.style;
        assert.equal(style.flex, 1);
        assert.equal(button.children.length, 1);
        const logo = button.children[0];
        assert.ok(logo.props.size + style.paddingHorizontal * 2 <= buttonWidth);
        const renderedLogo = logo.type(logo.props);
        if (logo.props.brand === 'Bugs') {
          assert.equal(renderedLogo.type, 'Image');
          assert.equal(renderedLogo.props.source, 'bugs-logo');
        } else {
          assert.equal(renderedLogo.type, 'Svg');
          assert.equal(renderedLogo.props.width, 28);
        }
      }
    }
  }
});

test('welcome post shows official profile and photo, toggles a bookmark heart and accepts local comments', () => {
  const screen = groupChannel();
  screen.tab('Media').props.onPress();
  assert.ok(screen.find(node => node.children.includes('피치톡에 오신 걸 환영해요!')));
  assert.equal(screen.find(node => node.children.includes('목업 게시글 · 실제 채널과 연동 전')), undefined);
  assert.equal(screen.find(node => node.type === 'Avatar' && node.props.name === '피치걸스').props.imageSource, 'group-banner');
  const photo = screen.find(node => node.props.accessibilityLabel === '피치걸스 단체사진');
  assert.equal(photo.props.source, 'welcome-photo');
  assert.equal(photo.props.resizeMode, 'contain');
  assert.equal(photo.props.style.width, '100%');
  assert.equal(photo.props.style.height, '100%');
  const photoFrame = screen.find(node => node.props.accessibilityLabel === '게시글 이미지 확대 보기');
  assert.equal(photoFrame.props.style.flexShrink, 0);
  const imageData = fs.readFileSync(path.join(__dirname, '../assets/group/peachtalk-welcome.png'));
  assert.equal(photoFrame.props.style.aspectRatio, imageData.readUInt32BE(16) / imageData.readUInt32BE(20));
  const button = label => screen.find(node => node.type === 'Button' && node.props.accessibilityLabel === label);
  assert.equal(button('싫어요'), undefined);
  assert.equal(button('좋아요').children.length, 2);
  assert.equal(button('좋아요').children[0].type, 'Heart');
  assert.deepEqual(button('좋아요').children[1].children, ['좋아요']);
  assert.equal(button('좋아요').props.accessibilityState.selected, false);
  assert.equal(button('좋아요').children[0].props.fill, 'none');
  button('좋아요').props.onPress();
  assert.equal(button('좋아요').props.accessibilityState.selected, true);
  assert.equal(button('좋아요').children[0].props.fill, '#F45B98');
  button('좋아요').props.onPress();
  assert.equal(button('좋아요').props.accessibilityState.selected, false);
  assert.equal(button('좋아요').children[0].props.fill, 'none');
  button('댓글').props.onPress();
  assert.equal(button('댓글').props.accessibilityState.expanded, true);
  assert.equal(button('댓글 등록').props.disabled, true);
  const input = () => screen.find(node => node.type === 'TextInput');
  input().props.onChangeText('   ');
  button('댓글 등록').props.onPress();
  assert.ok(screen.find(node => node.children[0] === '댓글 ' && node.children[1] === 0));
  input().props.onChangeText('  반가워요 💖  ');
  assert.equal(button('댓글 등록').props.disabled, false);
  button('댓글 등록').props.onPress();
  assert.ok(screen.find(node => node.children.includes('반가워요 💖') && node.props.preserveEmoji));
  assert.ok(screen.find(node => node.children.includes(screen.user.name)));
  assert.ok(screen.find(node => node.children[0] === '댓글 ' && node.children[1] === 1));
  assert.equal(input().props.value, '');
  assert.equal(screen.keyboard.dismissed, 2);
});

test('post image opens an uncropped full-screen preview and closes through the button or Android back', () => {
  const screen = groupChannel();
  screen.tab('Media').props.onPress();
  const openImage = () => screen.find(node => node.props.accessibilityLabel === '게시글 이미지 확대 보기').props.onPress();
  const modal = () => screen.find(node => node.type === 'Modal');
  assert.equal(modal(), undefined);
  openImage();
  assert.equal(screen.keyboard.dismissed, 2);
  assert.equal(modal().props.visible, true);
  const image = screen.find(node => node.props.accessibilityLabel === '확대한 피치걸스 단체사진');
  assert.equal(image.props.source, 'welcome-photo');
  assert.equal(image.props.resizeMode, 'contain');
  assert.equal(image.props.style.flex, 1);
  assert.equal(image.props.style.width, '100%');
  const viewer = screen.find(node => node.props.accessibilityViewIsModal);
  assert.deepEqual(viewer.props.style[1], { paddingTop: 24, paddingBottom: 20 });
  screen.find(node => node.props.accessibilityLabel === '확대 이미지 닫기').props.onPress();
  assert.equal(modal(), undefined);
  openImage();
  modal().props.onRequestClose();
  assert.equal(modal(), undefined);
});

test('pinned group tabs receive presses outside vertical scrolling and stop momentum when switching', () => {
  for (const width of [320, 390, 768]) {
    const screen = groupChannel(width);
    const mainScroll = () => screen.find(node => node.type === 'ScrollView' && !node.props.horizontal);
    const scrollCalls = [];
    mainScroll().props.ref.current = { scrollTo: options => scrollCalls.push(options) };
    mainScroll().children[0].props.onLayout({ nativeEvent: { layout: { height: 300 } } });
    screen.find(node => node.props.accessibilityRole === 'tablist').props.onLayout({ nativeEvent: { layout: { height: 64 } } });
    mainScroll().props.onScroll({ nativeEvent: { contentOffset: { y: 800 } } });
    assert.deepEqual(mainScroll().children[1].props.style, { height: 64 });
    const pinned = screen.find(node => node.props.style?.position === 'absolute' && node.children[0]?.props.accessibilityRole === 'tablist');
    assert.ok(pinned);
    assert.equal(pinned.props.style.top, 0);
    assert.equal(screen.findAll(node => node.props.accessibilityRole === 'tablist').length, 1);
    assert.equal(pinned.children[0].children[0].props.keyboardShouldPersistTaps, 'always');
    screen.tab('Video').props.onPress();
    assert.equal(screen.tab('Video').props.accessibilityState.selected, true);
    assert.deepEqual(scrollCalls.at(-1), { y: 300, animated: false });
    mainScroll().props.onScroll({ nativeEvent: { contentOffset: { y: 1200 } } });
    screen.tab('Media').props.onPress();
    assert.equal(screen.tab('Media').props.accessibilityState.selected, true);
    assert.deepEqual(scrollCalls.at(-1), { y: 300, animated: false });
    assert.ok(screen.find(node => node.children.includes('게시글')));
    mainScroll().props.onScroll({ nativeEvent: { contentOffset: { y: 160 } } });
    assert.equal(mainScroll().children[1].props.accessibilityRole, 'tablist');
    assert.equal(screen.findAll(node => node.props.accessibilityRole === 'tablist').length, 1);
    screen.tab('Artist').props.onPress();
    assert.equal(screen.tab('Artist').props.accessibilityState.selected, true);
    assert.deepEqual(scrollCalls.at(-1), { y: 160, animated: false });
  }
});
