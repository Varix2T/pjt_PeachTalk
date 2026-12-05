const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const ts = require('typescript');
const { createServices } = require('./helpers/loadServices.cjs');
const { ApiError } = createServices().load('src/services/apiClient.ts');
let slots = [], cursor = 0;
const React = {
  createElement: (type, props, ...children) => ({ type, props: props || {}, children }),
  useState: (value) => { const i = cursor++; if (!(i in slots)) slots[i] = value;
    return [slots[i], (next) => { slots[i] = typeof next === 'function' ? next(slots[i]) : next; }]; },
  useRef: (value) => { const i = cursor++; return slots[i] ||= { current: value }; },
  useEffect: () => {},
  useCallback: (fn) => fn,
};
function load(relative, imports, suffix = '') {
  const source = fs.readFileSync(path.join(__dirname, '..', relative), 'utf8') + suffix;
  const js = ts.transpileModule(source, { compilerOptions: {
    module: ts.ModuleKind.CommonJS, jsx: ts.JsxEmit.React, esModuleInterop: true,
  }}).outputText;
  const module = { exports: {} };
  new Function('require', 'module', 'exports', js)((name) => {
    if (name === 'react') return React;
    if (name in imports) return imports[name];
    if (name.includes('/theme/')) return { colors: {}, spacing: {}, fontSize: {}, fontWeight: {} };
    return new Proxy({}, { get: (_, key) => key });
  }, module, module.exports);
  return module.exports;
}
const native = { FlatList: 'FlatList', View: 'View', Text: 'Text', TextInput: 'TextInput', TouchableOpacity: 'Button',
  KeyboardAvoidingView: 'KeyboardAvoidingView', Platform: { OS: 'android' },
  Keyboard: { dismiss() {} },
  StyleSheet: { create: x => x }, useWindowDimensions: () => ({ width: 400 }) };
const find = (tree, type) => {
  if (!tree || typeof tree !== 'object') return undefined;
  if (tree.type === type) return tree;
  return tree.children.flat(Infinity).map(x => find(x, type)).find(Boolean);
};
async function main() {
  const input = load('src/components/common/ChatInput.tsx', {
    'react-native': native,
    '../../theme/typography': createServices().load('src/theme/typography.ts'),
  }).ChatInput;
  let accepted = 0, blocked = 0;
  const renderInput = props => { cursor = 0; return input(props); };
  const props = { onSend: () => { accepted++; return false; } };
  find(renderInput(props), 'TextInput').props.onChangeText('지워지면 안 되는 초안');
  find(renderInput(props), 'Button').props.onPress();
  assert.equal(find(renderInput(props), 'TextInput').props.value, '지워지면 안 되는 초안');
  const busy = { ...props, isLoading: true, onSendBlocked: () => blocked++ };
  find(renderInput(busy), 'Button').props.onPress();
  assert.equal(blocked, 1); assert.equal(accepted, 1);
  assert.equal(find(renderInput(busy), 'TextInput').props.editable, true);
  const refreshingInput = { ...props, sendDisabled: true };
  assert.equal(find(renderInput(refreshingInput), 'TextInput').props.editable, true);
  const attemptsBeforeRefresh = accepted;
  find(renderInput(refreshingInput), 'Button').props.onPress();
  assert.equal(accepted, attemptsBeforeRefresh);
  // Leaving and remounting a room restores its own unsent draft, never another room's.
  slots = []; cursor = 0;
  const draftProps = { draftKey: 'nia', onSend: () => false };
  find(renderInput(draftProps), 'TextInput').props.onChangeText('니아에게 쓰던 초안');
  slots = []; cursor = 0;
  assert.equal(find(renderInput({ ...draftProps, draftKey: 'aya' }), 'TextInput').props.value, '');
  slots = []; cursor = 0;
  assert.equal(find(renderInput(draftProps), 'TextInput').props.value, '니아에게 쓰던 초안');
  find(renderInput(draftProps), 'Button').props.onPress();
  slots = []; cursor = 0;
  assert.equal(find(renderInput(draftProps), 'TextInput').props.value, '니아에게 쓰던 초안');
  find(renderInput({ ...draftProps, onSend: () => true }), 'Button').props.onPress();
  slots = []; cursor = 0;
  assert.equal(find(renderInput(draftProps), 'TextInput').props.value, '');
  assert.equal(find(renderInput(draftProps), 'TextInput').props.submitBehavior, 'newline');
  assert.equal(find(renderInput(draftProps), 'TextInput').props.onSubmitEditing, undefined);
  const sentFromEnter = [];
  const enterProps = { enterToSend: true, onSend: text => { sentFromEnter.push(text); } };
  find(renderInput(enterProps), 'TextInput').props.onChangeText('엔터로 전송');
  const enterTree = renderInput(enterProps);
  const enterField = find(enterTree, 'TextInput');
  assert.equal(enterField.props.submitBehavior, 'submit');
  assert.equal(enterField.props.returnKeyType, 'send');
  assert.equal(enterField.props.onSubmitEditing, find(enterTree, 'Button').props.onPress);
  enterField.props.onSubmitEditing();
  assert.deepEqual(sentFromEnter, ['엔터로 전송']);
  assert.equal(find(renderInput(enterProps), 'TextInput').props.value, '');
  find(renderInput(enterProps), 'TextInput').props.onChangeText('보존할 초안');
  for (const blockedProps of [{ disabled: true }, { sendDisabled: true }, { isLoading: true }]) {
    find(renderInput({ ...enterProps, ...blockedProps }), 'TextInput').props.onSubmitEditing();
    assert.equal(sentFromEnter.length, 1);
    assert.equal(find(renderInput(enterProps), 'TextInput').props.value, '보존할 초안');
  }
  find(renderInput({ ...enterProps, onSend: () => false }), 'TextInput').props.onSubmitEditing();
  assert.equal(find(renderInput(enterProps), 'TextInput').props.value, '보존할 초안');
  for (const textScale of [0.9, 1, 1.2]) {
    const inputStyle = Object.assign({}, ...find(renderInput({ ...enterProps, textScale }), 'TextInput').props.style);
    assert.equal(inputStyle.fontSize, 14 * textScale);
    assert.equal(inputStyle.lineHeight, 20 * textScale);
  }
  // 잠금 안내: 입력창 대신 안내와 버튼만 보이고, 쓰던 초안은 잠금이 풀리면 그대로 돌아온다
  let planOpened = 0;
  find(renderInput(draftProps), 'TextInput').props.onChangeText('잠금 전 초안');
  const locked = renderInput({ ...draftProps, lockedNotice: { message: '내일 0시부터 대화할 수 있어요', actionTitle: '플랜 보기', onAction: () => planOpened++ } });
  assert.equal(find(locked, 'TextInput'), undefined);
  assert.ok(JSON.stringify(locked).includes('내일 0시부터 대화할 수 있어요'));
  find(locked, 'Button').props.onPress();
  assert.equal(planOpened, 1);
  assert.equal(find(renderInput({ ...draftProps, lockedNotice: { message: 'Max 안내' } }), 'Button'), undefined);
  assert.equal(find(renderInput(draftProps), 'TextInput').props.value, '잠금 전 초안');
  find(renderInput(draftProps), 'TextInput').props.onChangeText('');
  // 실제 화면 핸들러를 같은 렌더의 콜백으로 100번 호출: state 재렌더 전 경쟁을 재현한다.
  slots = []; cursor = 0;
  let resolveSend, calls = 0, failRefresh = true, copied = null;
  let waitForRefresh = false, resolveRefresh;
  let sendFailure = null;
  const refreshPending = new Promise(resolve => { resolveRefresh = resolve; });
  const reply = { id: 'ai-1', characterId: '12', sender: 'ai', text: '안녕!', status: 'sent' };
  const confirmedUser = { id: '100', characterId: '12', sender: 'user', text: '첫 메시지', status: 'sent' };
  let refreshed = [reply];
  const pageQueries = [], contextQueries = [];
  const navigationCalls = [];
  const savedModes = new Map();
  const historical = id => ({ ...reply, id, text: '이전 대화 ' + id });
  const sending = new Promise(resolve => { resolveSend = resolve; });
  const preferences = { textSize: '보통', enterToSend: false };
  const screen = load('src/screens/chat/ChatRoomScreen.tsx', {
    '../../types/chatPreferences': createServices().load('src/types/chatPreferences.ts'),
    'expo-audio': {
      useAudioPlayer: () => ({ replace() {}, play() {}, pause() {} }),
      useAudioPlayerStatus: () => ({ didJustFinish: false }),
    },
    'react-native': native,
    '../../components/chat/CinemaBgmButton': { useSavedVolume: () => ({ volume: 100 }) },
    'expo-audio': { useAudioPlayer: () => ({}), useAudioPlayerStatus: () => ({ error: null }) },
    '@react-navigation/native': { useFocusEffect: () => {} },
    '@react-native-async-storage/async-storage': { setItem: async (key, value) => { savedModes.set(key, value); } },
    '../../services/subscriptionService': { subscriptionService: { getTodayUsage: async () => { throw new Error('usage unavailable'); } } },
    '../../assets/cinemaCharacters': { getCinemaPresentation: () => undefined },
    'expo-clipboard': { setStringAsync: async text => { copied = text; } },
    'react-native-safe-area-context': { useSafeAreaInsets: () => ({ top: 24, bottom: 16 }) },
    '../../state/AppContext': { useApp: () => ({ findCharacter: id => (id === '12' ? { id: '12', code: 'komi', name: '코미' } : undefined),
      applyChatSessions() {},
      user: { id: '7', name: '신' }, chatPreferences: preferences, chatRoomSettings: { '12': { roomName: '코미' } }, reopenChatRoom() {} }) },
    '../../navigation/NavigationContext': { useRoute: () => ({ params: { characterId: '12' } }),
      useNavigation: () => ({ navigate: (...args) => navigationCalls.push(args) }) },
    '../../services/apiClient': { ApiError },
    '../../utils/proactiveRetry': createServices().load('src/utils/proactiveRetry.ts'),
    '../../services/chatService': { chatService: {
      sendMessage: (payload) => {
        calls++;
        return sendFailure ? Promise.reject(sendFailure) : sending.then(aiMessage => ({
          clientMessageId: payload.clientMessageId, userMessage: { ...confirmedUser, text: payload.text }, aiMessage,
        }));
      },
      retryMessage: async () => { throw sendFailure; },
      getMessagePage: async (_id, options) => {
        if (options) { pageQueries.push(options); return { items: [historical(options.cursor ? '198' : '202')], nextCursor: null }; }
        if (waitForRefresh) await refreshPending;
        if (failRefresh) throw new Error('synthetic refresh failure');
        return { items: refreshed, nextCursor: null };
      },
      getMessageContext: async (_id, messageId) => {
        contextQueries.push(messageId);
        return { items: ['199', '200', '201'].map(historical), previousCursor: '199', nextCursor: '201' };
      },
    } },
  }, '\nexports.testContent = ChatRoomContent;').testContent;
  slots[2] = false;
  const renderScreen = () => { cursor = 0; return screen({}); };
  preferences.textSize = '크게';
  preferences.enterToSend = true;
  assert.equal(find(renderScreen(), 'ChatInput').props.textScale, 1.2);
  assert.equal(find(renderScreen(), 'ChatInput').props.enterToSend, true);
  preferences.textSize = '보통';
  preferences.enterToSend = false;
  const send = find(renderScreen(), 'ChatInput').props.onSend;
  assert.equal(send('첫 메시지'), true);
  for (let i = 0; i < 100; i++) assert.equal(send('후속 메시지'), false);
  assert.equal(calls, 1);
  const waitingList = find(renderScreen(), 'FlatList');
  assert.equal(waitingList.props.inverted, true);
  const waitingMessage = waitingList.props.data[0];
  const optimisticUser = waitingList.props.data.find(message => message.sender === 'user');
  assert.equal(waitingMessage.sender, 'ai');
  const waitingKey = waitingList.props.keyExtractor(waitingMessage);
  const waitingRow = waitingList.props.renderItem({ item: waitingMessage, index: 0 });
  assert.equal(find(waitingRow, 'MessageBubble').props.isPending, true);
  assert.equal(find(waitingRow, 'MessageBubble').props.textScale, 1);
  assert.equal(waitingList.props.ListFooterComponent.children[0], '답변은 모두 AI가 생성한 내용이에요');
  assert.equal(find(renderScreen(), 'SlideDownNotice').props.visible, true);
  resolveSend(reply); await new Promise(resolve => setImmediate(resolve));
  assert.equal(find(renderScreen(), 'ChatInput').props.isLoading, false);
  let tree = renderScreen();
  const shown = find(tree, 'FlatList').props.data;
  assert.equal(find(tree, 'FlatList').props.keyExtractor(shown.find(message => message.sender === 'ai')), waitingKey);
  assert.equal(shown.some(message => message.id === waitingMessage.id), false);
  assert.equal(shown.find(message => message.sender === 'user').status, 'sent');
  assert.equal(shown.find(message => message.sender === 'user').id, confirmedUser.id);
  assert.equal(shown.some(message => message.id === optimisticUser.id), false);
  assert.equal(find(tree, 'FlatList').props.keyExtractor(shown.find(message => message.sender === 'user')), optimisticUser.id);
  assert.equal(shown.find(message => message.sender === 'ai').text, '안녕!');
  const refreshButton = find(tree, 'Button');
  assert.equal(refreshButton.props.accessibilityLabel, '다시 불러오기');
  assert.ok(JSON.stringify(tree).includes('최신 대화를 불러오지 못했어요.'));
  assert.ok(!JSON.stringify(tree).includes('메시지를 보내지 못했어요.'));
  refreshButton.props.onPress();
  await new Promise(resolve => setImmediate(resolve));
  assert.equal(calls, 1); // 조회 재시도 실패여도 POST는 늘어나지 않는다.
  assert.equal(find(renderScreen(), 'FlatList').props.data.length, shown.length);
  failRefresh = false;
  refreshed = shown;
  find(renderScreen(), 'Button').props.onPress();
  await new Promise(resolve => setImmediate(resolve));
  assert.equal(calls, 1);
  assert.ok(!JSON.stringify(renderScreen()).includes('최신 대화를 불러오지 못했어요.'));

  const list = find(renderScreen(), 'FlatList');
  list.props.onScrollBeginDrag();
  list.props.onScroll({ nativeEvent: { layoutMeasurement: { height: 400 }, contentOffset: { y: 500 }, contentSize: { height: 1400 } } });
  const latestButton = find(renderScreen(), 'Button');
  assert.equal(latestButton.props.accessibilityLabel, '최신 대화로 이동');
  list.props.onScroll({ nativeEvent: { contentOffset: { y: 0 } } });
  assert.ok(!JSON.stringify(renderScreen()).includes('최신 대화로 이동'));
  list.props.onScroll({ nativeEvent: { contentOffset: { y: 500 } } });
  find(renderScreen(), 'Button').props.onPress();
  assert.ok(!JSON.stringify(renderScreen()).includes('최신 대화로 이동'));
  let scrollCalls = 0;
  const scrollingList = find(renderScreen(), 'FlatList');
  scrollingList.props.ref.current = { scrollToOffset: options => { assert.equal(options.offset, 0); scrollCalls++; } };
  scrollingList.props.onScrollBeginDrag();
  scrollingList.props.onScroll({ nativeEvent: { layoutMeasurement: { height: 400 }, contentOffset: { y: 500 }, contentSize: { height: 1400 } } });
  scrollingList.props.onLayout();
  assert.equal(scrollCalls, 0); // Reading old messages should keep its position.
  find(renderScreen(), 'ChatInput').props.onComposerActivity();
  assert.equal(scrollCalls, 1); // Typing resumes following even after reading old messages.
  scrollingList.props.onScroll({ nativeEvent: { layoutMeasurement: { height: 200 }, contentOffset: { y: 500 }, contentSize: { height: 1400 } } });
  scrollingList.props.onLayout();
  assert.ok(!JSON.stringify(renderScreen()).includes('최신 대화로 이동'));
  assert.equal(scrollCalls, 2); // Keyboard resize must follow even if its scroll event cleared atBottom.
  scrollingList.props.ref.current = null;

  waitForRefresh = true;
  assert.equal(find(renderScreen(), 'ChatInput').props.onSend('다음 정상 메시지'), true);
  assert.equal(calls, 2);
  await new Promise(resolve => setImmediate(resolve));
  const inputDuringRefresh = find(renderScreen(), 'ChatInput').props;
  assert.equal(inputDuringRefresh.disabled, false); // Refresh must not blur the editable composer.
  assert.equal(inputDuringRefresh.sendDisabled, true);
  assert.equal(inputDuringRefresh.isLoading, false);
  resolveRefresh();
  await new Promise(resolve => setImmediate(resolve));

  // 불러오지 않은 검색 결과는 context로 교체하고, 양쪽 이력을 각각 cursor/after로 연결한다.
  await find(renderScreen(), 'ChatSearchModal').props.onSelect(historical('200'));
  assert.deepEqual(contextQueries, ['200']);
  assert.deepEqual(find(renderScreen(), 'FlatList').props.data.map(x => x.id), ['201', '200', '199']);
  find(renderScreen(), 'FlatList').props.ListFooterComponent.props.onPress();
  await new Promise(resolve => setImmediate(resolve));
  assert.deepEqual(pageQueries[0], { cursor: '199' });
  assert.equal(find(renderScreen(), 'FlatList').props.ListFooterComponent.children[0], '답변은 모두 AI가 생성한 내용이에요');
  assert.deepEqual(find(renderScreen(), 'FlatList').props.data.map(x => x.id), ['201', '200', '199', '198']);
  find(renderScreen(), 'FlatList').props.ListHeaderComponent.props.onPress();
  await new Promise(resolve => setImmediate(resolve));
  assert.deepEqual(pageQueries[1], { after: '201' });
  assert.deepEqual(find(renderScreen(), 'FlatList').props.data.map(x => x.id), ['202', '201', '200', '199', '198']);
  await find(renderScreen(), 'ChatSearchModal').props.onSelect(historical('200'));
  assert.equal(contextQueries.length, 1); // 이미 불러온 메시지는 추가 context 요청 없이 이동한다.
  // 입력 차단은 공지 말풍선을 표시하며, 차단 원문과 입력창 위 오류는 남기지 않는다.
  sendFailure = new ApiError('MESSAGE_BLOCKED', '부적절한 표현 또는 요청을 감지했습니다.', 400);
  assert.equal(find(renderScreen(), 'ChatInput').props.onSend('차단 대상 원문'), true);
  await new Promise(resolve => setImmediate(resolve));
  let blockedTree = renderScreen();
  let blockedList = find(blockedTree, 'FlatList');
  const notice = blockedList.props.data[0];
  assert.equal(notice.sender, 'ai');
  assert.equal(notice.text, sendFailure.message);
  assert.equal(notice.isBlockedNotice, true);
  assert.ok(!blockedList.props.data.some(message => message.text === '차단 대상 원문'));
  assert.ok(!JSON.stringify(blockedTree).includes('"accessibilityRole":"alert"'));
  assert.equal(find(blockedList.props.renderItem({ item: notice, index: 0 }), 'MessageBubble').props.isPending, false);
  await find(blockedList.props.renderItem({ item: notice, index: 0 }), 'MessageBubble').props.onRetry({ id: 'retry-blocked' });
  assert.equal(find(renderScreen(), 'FlatList').props.data.filter(message => message.isBlockedNotice).length, 2);
  sendFailure = null;
  find(renderScreen(), 'ChatInput').props.onSend('다음 정상 메시지');
  await new Promise(resolve => setImmediate(resolve));
  assert.equal(find(renderScreen(), 'FlatList').props.data.filter(message => message.isBlockedNotice).length, 2);
  // 한도 초과(429): 말풍선·오류 문구 없이 글을 입력창에 되돌리고 0회로 잠근다 (S15P31C109-292)
  assert.equal(find(renderScreen(), 'ChatInput').props.remainingQuota, undefined); // 사용량을 모르면 표시하지 않는다
  sendFailure = new ApiError('USAGE_LIMIT_EXCEEDED', '오늘 이용 횟수를 모두 사용했어요.', 429);
  const callsBeforeLimit = calls;
  assert.equal(find(renderScreen(), 'ChatInput').props.onSend('한도 초과 원문'), true);
  await new Promise(resolve => setImmediate(resolve));
  const limitedTree = renderScreen();
  const limitedInput = find(limitedTree, 'ChatInput').props;
  assert.ok(!find(limitedTree, 'FlatList').props.data.some(message => message.text === '한도 초과 원문'));
  assert.equal(limitedInput.restoreDraft.text, '한도 초과 원문');
  assert.equal(limitedInput.remainingQuota, 0);
  assert.equal(limitedInput.disabled, true);
  assert.equal(limitedInput.lockedNotice.message, '내일 0시부터 대화할 수 있어요'); // 입력창 자리에 안내
  assert.equal(limitedInput.lockedNotice.actionTitle, '플랜 보기'); // 플랜을 모르면(조회 실패) FREE·PRO처럼 버튼을 보여 준다
  assert.ok(!JSON.stringify(limitedTree).includes('오늘 이용 횟수를 모두 사용했어요.')); // 서버 오류 문구를 실패 안내로 남기지 않는다
  assert.equal(limitedInput.onSend('잠긴 상태의 전송'), false);
  assert.equal(calls, callsBeforeLimit + 1);
  sendFailure = null;
  const bubble =load('src/components/common/MessageBubble.tsx', { 'react-native': native }).MessageBubble;
  const pendingBubble = bubble({ message: waitingMessage, character: { id: '12', code: 'komi', name: '코미' }, isPending: true });
  assert.ok(find(pendingBubble, 'Avatar'));
  assert.ok(find(pendingBubble, 'ReplyPendingIndicator'));
  const completedBubble = bubble({ message: reply, character: { id: '12', code: 'komi', name: '코미' } });
  assert.ok(find(completedBubble, 'Avatar'));
  assert.equal(find(completedBubble, 'ReplyPendingIndicator'), undefined);
  const beforeSwitch = find(renderScreen(), 'FlatList').props.data.map(message => message.id);
  let actions = find(renderScreen(), 'AppHeader').props.rightActions;
  assert.deepEqual(actions.map(action => action.icon), ['film', 'search', 'more-vertical']);
  assert.equal(actions[2].accessibilityLabel, '채팅방 더보기');
  const chatMenu = find(renderScreen(), 'AppHeader').props.titleAccessory;
  assert.equal(chatMenu.props.menuVisible, false);
  actions[2].onPress();
  const openedChatMenu = find(renderScreen(), 'AppHeader').props.titleAccessory;
  assert.equal(openedChatMenu.props.characterId, '12');
  assert.equal(openedChatMenu.props.menuVisible, true);
  assert.equal(openedChatMenu.children[0].props.label, '대사 음량');
  assert.deepEqual(navigationCalls, []);
  openedChatMenu.props.onCloseMenu();
  assert.equal(find(renderScreen(), 'AppHeader').props.titleAccessory.props.menuVisible, false);
  openedChatMenu.props.onOpenRoomSettings();
  assert.deepEqual(navigationCalls, [['ChatRoomSettings', { characterId: '12' }]]);
  actions[0].onPress();
  preferences.textSize = '작게';
  assert.equal(find(renderScreen(), 'CinemaChatView').props.textScale, 0.9);
  preferences.textSize = '보통';
  assert.ok(find(renderScreen(), 'CinemaChatView'));
  assert.equal(savedModes.get('chat-view-mode:7:12'), 'cinema');
  actions = find(renderScreen(), 'AppHeader').props.rightActions;
  assert.deepEqual(actions.map(action => action.icon), ['chat', 'search', 'more-vertical']);
  assert.equal(actions[0].accessibilityLabel, '채팅 버전으로 전환');
  actions[1].onPress();
  assert.equal(find(renderScreen(), 'ChatSearchModal').props.visible, true);
  find(renderScreen(), 'ChatSearchModal').props.onClose();
  actions[2].onPress();
  const cinemaBgm = find(renderScreen(), 'AppHeader').props.titleAccessory;
  assert.equal(cinemaBgm.type, chatMenu.type);
  assert.equal(cinemaBgm.props.characterId, '12');
  assert.equal(cinemaBgm.props.characterCode, 'komi');
  assert.equal(cinemaBgm.props.bgmAvailable, chatMenu.props.bgmAvailable);
  assert.equal(cinemaBgm.children[0].props.label, '대사 음량');
  assert.equal(cinemaBgm.props.menuVisible, true);
  cinemaBgm.props.onCloseMenu();
  cinemaBgm.props.onOpenRoomSettings();
  assert.deepEqual(navigationCalls, [
    ['ChatRoomSettings', { characterId: '12' }],
    ['ChatRoomSettings', { characterId: '12' }],
  ]);
  actions[0].onPress();
  assert.equal(savedModes.get('chat-view-mode:7:12'), 'chat');
  assert.deepEqual(find(renderScreen(), 'FlatList').props.data.map(message => message.id), beforeSwitch);
  console.log('Send UI checks passed: first-only concurrency, rejection draft, busy notice, unlock. Hook harness; no device rendering.');
}
// 관리자가 숨긴 캐릭터의 대화방 (S15P31C109-405)
async function hiddenRoom() {
  const applied = [];
  let hidden = false, sendCalls = 0;
  const roomCharacter = () => ({ id: '12', code: 'komi', name: '코미', profileImageUrl: null, unreadCount: 0, ...(hidden && { hidden: true, bgmAvailable: false }) });
  const imports = {
    '../../types/chatPreferences': createServices().load('src/types/chatPreferences.ts'),
    'react-native': native,
    '../../components/chat/CinemaBgmButton': { useSavedVolume: () => ({ volume: 100 }) },
    'expo-audio': { useAudioPlayer: () => ({}), useAudioPlayerStatus: () => ({ error: null }) },
    '@react-navigation/native': { useFocusEffect: () => {} },
    '@react-native-async-storage/async-storage': { setItem: async () => {} },
    '../../services/subscriptionService': { subscriptionService: { getTodayUsage: async () => { throw new Error('usage unavailable'); } } },
    '../../assets/cinemaCharacters': { getCinemaPresentation: () => undefined },
    'react-native-safe-area-context': { useSafeAreaInsets: () => ({ top: 24, bottom: 16 }) },
    '../../state/AppContext': { useApp: () => ({
      findCharacter: id => (id === '12' ? roomCharacter() : undefined),
      applyChatSessions: (sessions, complete) => applied.push({ sessions, complete }),
      user: { id: '7', name: '신' }, chatPreferences: { textSize: '보통', enterToSend: false },
      chatRoomSettings: { '12': { roomName: '코미' } }, reopenChatRoom() {},
    }) },
    '../../navigation/NavigationContext': { useRoute: () => ({ params: { characterId: route } }), useNavigation: () => ({ navigate() {} }) },
    '../../services/apiClient': { ApiError },
    '../../utils/proactiveRetry': createServices().load('src/utils/proactiveRetry.ts'),
    '../../services/chatService': { chatService: {
      sendMessage: async () => { sendCalls++; throw new ApiError('CHARACTER_HIDDEN', '지금은 대화할 수 없는 캐릭터입니다.', 409); },
      retryMessage: async () => { throw new Error('not used'); },
      getMessagePage: async () => ({ items: [], nextCursor: null }),
    } },
  };
  let route = '12';
  const module = load('src/screens/chat/ChatRoomScreen.tsx', imports, '\nexports.testContent = ChatRoomContent; exports.testLookup = ChatRoomLookup;');
  // 어느 쪽에도 없는 캐릭터면 대화방 대신 서버에 물어보는 화면을 그린다
  route = '99';
  cursor = 0;
  assert.equal(module.ChatRoomScreen({}).type, module.testLookup);
  route = '12';
  cursor = 0;
  assert.equal(module.ChatRoomScreen({}).type, module.testContent);

  // 대화방을 연 사이에 숨겨짐: 보내면 409 → 말풍선을 지우고 글을 되돌리며 숨김으로 알린다
  slots = []; cursor = 0;
  const render = () => { cursor = 0; return module.testContent({}); };
  render();
  slots[2] = false; // 대화 불러오기 끝남
  assert.equal(find(render(), 'ChatInput').props.onSend('숨기기 직전 메시지'), true);
  await new Promise(resolve => setImmediate(resolve));
  await new Promise(resolve => setImmediate(resolve));
  assert.equal(sendCalls, 1);
  assert.equal(applied.length, 1);
  assert.equal(applied[0].complete, false);
  assert.deepEqual([applied[0].sessions[0].characterId, applied[0].sessions[0].characterHidden], ['12', true]);
  let tree = render();
  assert.equal(find(tree, 'FlatList').props.data.some(message => message.sender === 'user'), false);
  assert.equal(find(tree, 'ChatInput').props.restoreDraft.text, '숨기기 직전 메시지');

  // 숨긴 캐릭터로 다시 그리면 입력창 자리에 안내가 보이고 보내기·재전송이 막힌다
  hidden = true;
  tree = render();
  const chatInput = find(tree, 'ChatInput');
  assert.deepEqual(chatInput.props.lockedNotice, { message: module.HIDDEN_CHARACTER_NOTICE });
  assert.equal(chatInput.props.disabled, true);
  assert.equal(chatInput.props.onSend('또 보내기'), false);
  assert.ok(find(tree, 'FlatList')); // 지난 대화 목록은 그대로 보인다
  assert.equal(sendCalls, 1);
  console.log('Hidden character room checks passed: lookup, send rejection, read-only input.');
}

main().then(hiddenRoom).catch(error => { console.error(error); process.exitCode = 1; });
