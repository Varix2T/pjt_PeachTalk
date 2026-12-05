import { Text } from '../../components/common/AppText';
import { KeyboardScreen } from '../../components/common/KeyboardScreen';
import React, { useState, useEffect, useRef, useCallback } from 'react';
import {
  View,
  TouchableOpacity,
  StyleSheet,
  FlatList,
  Image,
  Keyboard,
  AppState,
} from 'react-native';
import { useFocusEffect } from '@react-navigation/native';
import AsyncStorage from '@react-native-async-storage/async-storage';
import * as Clipboard from 'expo-clipboard';
import type { PlanTier } from '../../types/subscription';
import { subscriptionService } from '../../services/subscriptionService';
import { ErrorState, LoadingState } from '../../components/common/FeedbackStates';
import { ChatMessage, SendMessageResult } from '../../types/chat';
import { useApp } from '../../state/AppContext';
import { useNavigation, useRoute } from '../../navigation/NavigationContext';
import { chatService } from '../../services/chatService';
import { ApiError } from '../../services/apiClient';
import { sendWaitingForProactive } from '../../utils/proactiveRetry';
import { colors } from '../../theme/colors';
import { spacing } from '../../theme/spacing';
import { fontSize, fontWeight } from '../../theme/typography';
import { AppHeader } from '../../components/common/AppHeader';
import { MessageBubble } from '../../components/common/MessageBubble';
import { SlideDownNotice } from '../../components/common/SlideDownNotice';
import { PhotocardDialog } from '../../components/common/PhotocardDialog';
import type { Photocard } from '../../types/photocard';
import { ChatInput } from '../../components/common/ChatInput';
import { Icon } from '../../components/common/Icon';
import { CinemaBgmButton, useSavedVolume, VolumeSlider } from '../../components/chat/CinemaBgmButton';
import { CinemaChatView } from '../../components/chat/CinemaChatView';
import { ChatSearchModal } from '../../components/chat/ChatSearchModal';
import { showNotice } from '../../state/noticeStore';
import { CHAT_TEXT_SCALE } from '../../types/chatPreferences';
import { useAudioPlayer, useAudioPlayerStatus } from 'expo-audio';

// 차단 공지는 화면에서만 표시하며 서버의 실제 AI 답변과 구분한다.
type RoomMessage = ChatMessage & { isBlockedNotice?: true };
type ChatViewMode = 'chat' | 'cinema';

// 관리자가 숨긴 캐릭터의 대화방 (S15P31C109-405). 입력창 자리에 보이는 안내
export const HIDDEN_CHARACTER_NOTICE = '더 이상 대화할 수 없는 캐릭터예요';

// A route change starts a separate screen state, so a delayed response from the
// previous character cannot replace this room's messages.
export const ChatRoomScreen: React.FC = () => {
  const route = useRoute<{ characterId: string }>();
  const { findCharacter } = useApp();
  const characterId = route.params?.characterId;
  // 캐릭터 목록에도 숨긴 캐릭터에도 없으면 서버에 물어본다 (푸시로 바로 들어온 숨긴 캐릭터 등, 405)
  if (!findCharacter(characterId)) return <ChatRoomLookup key={characterId} characterId={characterId} />;
  return <ChatRoomContent key={characterId} />;
};

// 아직 모르는 캐릭터의 대화방: 대화방 열기 응답으로 숨긴 캐릭터인지 확인한다
// 숨긴 캐릭터면 공통 상태에 넣어 대화방이 읽기 전용으로 열리고, 아니면 캐릭터 목록을 다시 받는다
const ChatRoomLookup: React.FC<{ characterId?: string }> = ({ characterId }) => {
  const { applyChatSessions, refreshCharactersSilently } = useApp();
  const navigation = useNavigation();
  const [error, setError] = useState<string | null>(null);
  const [attempt, setAttempt] = useState(0);

  useEffect(() => {
    let active = true;
    setError(null);
    if (!characterId) {
      setError('대화방을 찾지 못했어요.');
      return () => { active = false; };
    }
    chatService.openChat(characterId).then(async (session) => {
      if (!active) return;
      if (session.characterHidden) {
        applyChatSessions([session], false);
        return;
      }
      // 로딩 화면 없이 다시 받는다 (refreshCharacters는 앱 전체를 로딩 화면으로 바꾼다)
      await refreshCharactersSilently();
      // 목록을 다시 받아도 없으면 이 화면이 그대로 남으므로 안내한다
      if (active) setError('캐릭터 정보를 불러오지 못했어요.');
    }).catch((failure: unknown) => {
      // 숨긴 캐릭터인데 대화방이 없으면 409 CHARACTER_HIDDEN (서버 문구를 그대로 보여 준다)
      if (active) setError(failure instanceof ApiError ? failure.message : '대화를 불러오지 못했어요. 다시 시도해주세요.');
    });
    return () => { active = false; };
  }, [characterId, attempt]);

  return (
    <View style={styles.container}>
      <AppHeader compact title="대화방" textColor={colors.chatTitle} backgroundColor={colors.backgroundSecondary}
        onBack={() => navigation.goBack()} />
      {error ? <ErrorState message={error} onRetry={() => setAttempt((value) => value + 1)} />
        : <LoadingState message="대화를 불러오고 있어요…" />}
    </View>
  );
};

const ChatRoomContent: React.FC = () => {
  const { findCharacter, applyChatSessions, user, chatRoomSettings, reopenChatRoom, markCharacterRead, chatPreferences } = useApp();
  const textScale = CHAT_TEXT_SCALE[chatPreferences.textSize];
  const navigation = useNavigation();
  const route = useRoute<{ characterId: string }>();

  const characterId = route.params?.characterId;
  // ChatRoomScreen이 캐릭터를 찾은 뒤에만 이 화면을 그린다
  const character = findCharacter(characterId)!;
  const roomSettings = chatRoomSettings[character.id];
  // 관리자가 숨긴 캐릭터 (405): 지난 대화 읽기·검색·이미 만든 음성 듣기만 된다
  const readOnly = character.hidden === true;
  // 보내는 중이나 음성 요청 중에 서버가 숨김을 알려 주면 공통 상태에 숨김으로 넣는다 → 다시 그리면 읽기 전용이 된다
  const markHidden = () => applyChatSessions([{
    characterId: character.id, characterName: character.name, characterProfileImageUrl: character.profileImageUrl ?? null,
    characterHidden: true, unreadCount: character.unreadCount, updatedAt: new Date().toISOString(),
  }], false);
  const isCharacterHidden = (failure: unknown) => failure instanceof ApiError && failure.code === 'CHARACTER_HIDDEN';

  const [messages, setMessages] = useState<RoomMessage[]>([]);
  const [isLoading, setIsLoading] = useState(false);
  const [isHistoryLoading, setIsHistoryLoading] = useState(true);
  const [historyError, setHistoryError] = useState<string | null>(null);
  const [sendError, setSendError] = useState<string | null>(null);
  const sendLock = useRef(false);
  const atBottom = useRef(true);
  const lastReplyId = useRef<string | undefined>(undefined);
  const [hasNewReply, setHasNewReply] = useState(false);
  const [showLatestButton, setShowLatestButton] = useState(false);
  const [isReplyDelayed, setIsReplyDelayed] = useState(false);
  // 화면을 떠나면 선제발화 대기 중인 자동 재전송을 멈춘다
  const isMounted = useRef(true);
  useEffect(() => {
    isMounted.current = true;
    return () => { isMounted.current = false; };
  }, []);
  useEffect(() => {
    setIsReplyDelayed(false);
    if (!isLoading) return;
    const timer = setTimeout(() => setIsReplyDelayed(true), 8000);
    return () => clearTimeout(timer);
  }, [isLoading]);
  useEffect(() => {
    const latest = [...messages].reverse().find(message => message.sender === 'ai');
    if (latest?.id && latest.id !== lastReplyId.current && !atBottom.current) setHasNewReply(true);
    lastReplyId.current = latest?.id;
  }, [messages]);
  const scrollToLatest = () => {
    pendingSearch.current = null;
    setHighlightedMessageId(null);
    atBottom.current = true;
    setHasNewReply(false);
    setShowLatestButton(false);
    flatListRef.current?.scrollToOffset({ offset: 0, animated: false });
  };
  const [showSendNotice, setShowSendNotice] = useState(false);
  const [copyNotice, setCopyNotice] = useState<string | null>(null);
  // 방금 얻은 포토카드. 값이 있으면 획득 알림 창을 띄운다 (S15P31C109-382)
  const [acquiredPhotocard, setAcquiredPhotocard] = useState<Photocard | null>(null);
  const viewModeKey = `chat-view-mode:${user.id}:${character.id}`;
  const [roomViewMode, setRoomViewMode] = useState<{ key: string; mode: ChatViewMode }>();
  const viewMode = roomViewMode?.key === viewModeKey ? roomViewMode.mode : 'chat';

  useEffect(() => {
    let active = true;
    AsyncStorage.getItem(viewModeKey).then((savedMode) => {
      if (!active || (savedMode !== 'chat' && savedMode !== 'cinema')) return;
      // A mode chosen while storage is loading takes priority over the saved value.
      setRoomViewMode((current) => current?.key === viewModeKey ? current : { key: viewModeKey, mode: savedMode });
    }).catch(() => {});
    return () => { active = false; };
  }, [viewModeKey]);

  function setViewMode(mode: ChatViewMode) {
    setRoomViewMode({ key: viewModeKey, mode });
  }
  const isCinema = viewMode === 'cinema';
  const cinemaHeaderRef = useRef<View>(null);
  const [cinemaMenuTop, setCinemaMenuTop] = useState<number | null>(null);

  // 모달 및 메뉴 상태
  const [isSearchVisible, setIsSearchVisible] = useState(false);
  const [highlightedMessageId, setHighlightedMessageId] = useState<string | null>(null);

  const flatListRef = useRef<FlatList>(null);
  const searchScrollTimer = useRef<ReturnType<typeof setTimeout> | null>(null);
  const pendingSearch = useRef<{ id: string; attempts: number } | null>(null);
  const refreshLock = useRef(false);
  const [isRefreshing, setIsRefreshing] = useState(false);
  const [refreshError, setRefreshError] = useState<string | null>(null);
  const [pendingReply, setPendingReply] = useState<ChatMessage | null>(null);
  const replyRowKeys = useRef(new Map<string, string>());
  const followComposer = useRef(false);
  const composeScrollTimer = useRef<ReturnType<typeof setTimeout> | null>(null);
  const displayedMessages = isLoading && pendingReply ? [...messages, pendingReply] : messages;
  const previousCursor = useRef<string | null>(null);
  const nextCursor = useRef<string | null>(null);
  const historyWindow = useRef(0);
  const pagingLock = useRef(false);
  const [paging, setPaging] = useState(false);
  const contextRequest = useRef(0);

  // 오늘 남은 대화 횟수 (S15P31C109-292). null: 아직 모름(조회 전·실패) → 표시만 숨기고 입력은 막지 않는다
  // planCode·resetsAt은 사용량 조회(SUB-3)로만 알 수 있어, 전송 응답·429로만 바뀐 경우 null일 수 있다
  const [quota, setQuota] = useState<{ remaining: number; planCode: PlanTier | null; resetsAt: string | null } | null>(null);
  const [restoreDraft, setRestoreDraft] = useState<{ id: number; text: string } | undefined>(undefined);
  const usageRequest = useRef(0);
  const quotaRef = useRef(quota);
  quotaRef.current = quota;
  const isQuotaExhausted = quota?.remaining === 0;

  const loadUsage = async () => {
    const request = ++usageRequest.current;
    try {
      const usage = await subscriptionService.getTodayUsage();
      if (request !== usageRequest.current) return;
      setQuota({ remaining: usage.chat?.remaining ?? 0, planCode: usage.planCode, resetsAt: usage.resetsAt });
    } catch {
      // 조회 실패는 대화를 막지 않는다. 다음 전송 응답이나 재진입 때 다시 알게 된다
    }
  };

  // 전송 응답·429로 남은 횟수가 바뀌면, 진행 중인 사용량 조회의 오래된 결과가 덮어쓰지 않게 한다
  const applyRemaining = (remaining: number) => {
    usageRequest.current++;
    setQuota((previous) => ({ remaining, planCode: previous?.planCode ?? null, resetsAt: previous?.resetsAt ?? null }));
  };

  // 화면에 들어올 때마다(플랜 화면에서 돌아올 때 포함) 다시 조회한다
  useFocusEffect(useCallback(() => {
    void loadUsage();
  }, []));

  // 앱이 다시 앞으로 오면, 다음 날 0시가 지났거나 다 쓴 상태일 때 다시 조회해 잠금을 푼다
  useEffect(() => {
    const subscription = AppState.addEventListener('change', (state) => {
      if (state !== 'active') return;
      const current = quotaRef.current;
      const reset = current?.resetsAt ? Date.parse(current.resetsAt) : NaN;
      if (current?.remaining === 0 || (!Number.isNaN(reset) && Date.now() >= reset)) void loadUsage();
    });
    return () => subscription.remove();
  }, []);

  useEffect(() => {
    const latest = messages[messages.length - 1];
    if (latest && /^\d+$/.test(latest.id) && nextCursor.current === null && atBottom.current) markCharacterRead(character.id, latest.id);
  }, [messages]);

  const handleComposerActivity = () => {
    followComposer.current = true;
    scrollToLatest();
    if (composeScrollTimer.current) clearTimeout(composeScrollTimer.current);
    composeScrollTimer.current = setTimeout(() => {
      if (followComposer.current) flatListRef.current?.scrollToOffset({ offset: 0, animated: false });
    }, 120);
  };
  useEffect(() => {
    const keyboard = Keyboard.addListener('keyboardDidShow', handleComposerActivity);
    return () => {
      keyboard.remove();
      if (composeScrollTimer.current) clearTimeout(composeScrollTimer.current);
    };
  }, []);

  const scrollToSearchResult = () => {
    if (!pendingSearch.current) return;
    const chronologicalIndex = displayedMessages.findIndex((message) => message.id === pendingSearch.current?.id);
    const index = chronologicalIndex < 0 ? -1 : displayedMessages.length - 1 - chronologicalIndex;
    if (index >= 0) flatListRef.current?.scrollToIndex({ index, animated: false, viewPosition: 0.45 });
  };

  useEffect(() => {
    if (!isCinema && !isSearchVisible && highlightedMessageId) {
      searchScrollTimer.current = setTimeout(scrollToSearchResult, 120);
    }
    return () => {
      if (searchScrollTimer.current) clearTimeout(searchScrollTimer.current);
    };
  }, [viewMode, highlightedMessageId, messages, isSearchVisible]);

  const selectSearchResult = async (message: ChatMessage) => {
    if (sendLock.current || refreshLock.current) { setShowSendNotice(true); return; }
    const request = ++contextRequest.current;
    setIsSearchVisible(false);
    setHistoryError(null);
    if (!messages.some(({ id }) => id === message.id)) {
      setIsHistoryLoading(true);
      try {
        const context = await chatService.getMessageContext(character.id, message.id);
        if (request !== contextRequest.current) return;
        historyWindow.current++;
        previousCursor.current = context.previousCursor;
        nextCursor.current = context.nextCursor;
        setMessages(context.items);
      } catch (failure) {
        if (request === contextRequest.current) setRefreshError(failure instanceof Error ? failure.message : '주변 대화를 불러오지 못했어요.');
        return;
      } finally { if (request === contextRequest.current) setIsHistoryLoading(false); }
    } else setIsHistoryLoading(false);
    atBottom.current = false;
    followComposer.current = false;
    pendingSearch.current = { id: message.id, attempts: 0 };
    setHighlightedMessageId(message.id);
    setViewMode('chat');
  };

  // 메시지 로드
  const loadMessages = async () => {
    const request = ++historyWindow.current;
    const page = await chatService.getMessagePage(character.id);
    if (request !== historyWindow.current) return;
    previousCursor.current = page.nextCursor;
    nextCursor.current = null;
    setMessages((previous) => {
      const notices = previous.filter((message) => message.isBlockedNotice);
      return notices.length ? [...page.items, ...notices].sort((a, b) =>
        Date.parse(a.createdAt) - Date.parse(b.createdAt)) : page.items;
    });
  };

  const loadHistoryPage = async (direction: 'older' | 'newer') => {
    const cursor = direction === 'older' ? previousCursor.current : nextCursor.current;
    if (!cursor || pagingLock.current || sendLock.current || isHistoryLoading || refreshLock.current) return;
    pagingLock.current = true;
    setPaging(true);
    const request = historyWindow.current;
    try {
      const page = await chatService.getMessagePage(character.id, direction === 'older' ? { cursor } : { after: cursor });
      if (request !== historyWindow.current) return;
      if (direction === 'older') previousCursor.current = page.nextCursor;
      else nextCursor.current = page.nextCursor;
      setMessages((previous) => {
        const combined = direction === 'older' ? [...page.items, ...previous] : [...previous, ...page.items];
        return [...new Map(combined.map((item) => [item.id, item])).values()];
      });
      setRefreshError(null);
    } catch (failure) {
      if (request === historyWindow.current) setRefreshError(failure instanceof Error ? failure.message : '대화를 더 불러오지 못했어요.');
    } finally { pagingLock.current = false; setPaging(false); }
  };

  // 목록 조회 실패는 이미 성공한 전송을 실패로 바꾸지 않는다.
  const refreshMessages = async () => {
    if (refreshLock.current) return;
    refreshLock.current = true;
    setIsRefreshing(true);
    try {
      await loadMessages();
      setRefreshError(null);
    } catch {
      setRefreshError('최신 대화를 불러오지 못했어요.');
    } finally {
      refreshLock.current = false;
      setIsRefreshing(false);
    }
  };

  const retryRefresh = () => {
    if (!sendLock.current) void refreshMessages();
  };

  const showSentReply = ({ clientMessageId, userMessage, aiMessage, remainingQuota, acquiredPhotocard: acquired }: SendMessageResult) => {
    if (typeof remainingQuota === 'number') applyRemaining(remainingQuota);
    if (acquired) setAcquiredPhotocard(acquired);
    // Both confirmed messages keep their optimistic row keys while taking server IDs.
    replyRowKeys.current.set(userMessage.id, clientMessageId);
    replyRowKeys.current.set(aiMessage.id, `pending-${clientMessageId}`);
    setMessages((previous) => {
      const remaining = previous.filter((message) => message.id !== userMessage.id && message.id !== aiMessage.id);
      const hasOptimisticMessage = remaining.some((message) => message.id === clientMessageId);
      const sent = remaining.map((message) => message.id === clientMessageId ? userMessage : message);
      if (!hasOptimisticMessage) sent.push(userMessage);
      return [...sent, aiMessage];
    });
  };

  const reloadHistory = async () => {
    setIsHistoryLoading(true);
    setHistoryError(null);
    try {
      await loadMessages();
    } catch {
      setHistoryError('대화를 불러오지 못했어요. 다시 시도해주세요.');
    } finally {
      setIsHistoryLoading(false);
    }
  };

  useEffect(() => {
    let active = true;
    reopenChatRoom(character.id);
    setMessages([]);
    setIsHistoryLoading(true);
    setHistoryError(null);
    chatService.openChat(character.id).then((session) => {
      // 대화방을 여는 사이에 숨겨졌거나 숨김이 풀렸으면 공통 상태를 맞춘다 (405)
      if (active) applyChatSessions([session], false);
      return chatService.getMessagePage(character.id);
    }).then((page) => {
      if (active) {
        previousCursor.current = page.nextCursor;
        nextCursor.current = null;
        setMessages(page.items);
      }
    }).catch(() => {
      if (active) setHistoryError('대화를 불러오지 못했어요. 다시 시도해주세요.');
    }).finally(() => {
      if (active) setIsHistoryLoading(false);
    });
    return () => { active = false; contextRequest.current++; historyWindow.current++; };
  }, [character.id]);

  const showBlockedNotice = (failure: unknown, clientMessageId: string): boolean => {
    if (!(failure instanceof ApiError) || !['MESSAGE_BLOCKED', 'AI_REPLY_BLOCKED'].includes(failure.code)) return false;
    if (failure.code === 'MESSAGE_BLOCKED') {
      const notice: RoomMessage = {
        id: `blocked-notice-${clientMessageId}`, characterId: character.id,
        sender: 'ai', text: failure.message, createdAt: new Date().toISOString(),
        status: 'sent', voiceState: 'none', isBlockedNotice: true,
      };
      replyRowKeys.current.set(notice.id, `pending-${clientMessageId}`);
      setMessages((previous) => [...previous.filter((message) => message.id !== clientMessageId), notice]);
      setSendError(null);
    } else {
      setMessages((previous) => previous.filter((message) => message.id !== clientMessageId));
      setSendError(failure.message);
    }
    return true;
  };

  // 429 USAGE_LIMIT_EXCEEDED: 오늘 한도를 다 씀(다른 기기에서 쓴 경우 포함). 0회 상태로 바꾸고 자세한 정보를 다시 조회한다
  const isUsageLimit = (failure: unknown): boolean => {
    if (!(failure instanceof ApiError) || failure.code !== 'USAGE_LIMIT_EXCEEDED') return false;
    applyRemaining(0);
    setSendError(null);
    void loadUsage();
    return true;
  };

  // 메시지 전송
  const sendAcceptedMessage = async (text: string) => {
    setSendError(null);
    const clientMessageId = `msg-user-${Date.now()}`;
    pendingSearch.current = null;
    setHighlightedMessageId(null);
    atBottom.current = true;
    followComposer.current = true;
    setHasNewReply(false);
    setPendingReply({ id: `pending-${clientMessageId}`, characterId: character.id,
      sender: 'ai', text: '', createdAt: new Date().toISOString(), status: 'sending', voiceState: 'none' });
    setIsLoading(true);
    setMessages((previous) => [...previous, {
      id: clientMessageId, characterId: character.id, sender: 'user', text,
      createdAt: new Date().toISOString(), status: 'sending', voiceState: 'none',
    }]);

    try {
      // 캐릭터가 먼저 말을 거는 중(409)이면 "입력 중" 표시를 둔 채 기다렸다 같은 메시지로 다시 보낸다.
      // 성공 뒤 refreshMessages가 그사이 저장된 선제발화 메시지도 함께 불러온다
      const result = await sendWaitingForProactive((attempt) => attempt === 0
        ? chatService.sendMessage({ characterId: character.id, text, clientMessageId })
        : chatService.retryMessage(character.id, clientMessageId), { isActive: () => isMounted.current });
      showSentReply(result);
      setIsLoading(false);
      await refreshMessages();
    } catch (failure) {
      if (showBlockedNotice(failure, clientMessageId)) return;
      if (isCharacterHidden(failure)) {
        // 대화방을 연 사이에 숨겨짐: 서버에 저장되지 않았으므로 말풍선을 지우고 글을 입력창에 되돌린 뒤 읽기 전용으로 바꾼다
        setMessages((previous) => previous.filter((message) => message.id !== clientMessageId));
        setRestoreDraft((previous) => ({ id: (previous?.id ?? 0) + 1, text }));
        markHidden();
        return;
      }
      if (isUsageLimit(failure)) {
        // 한도 초과: 서버에 저장되지 않았으므로 말풍선을 지우고 글을 입력창에 되돌린다. 재시도 버튼은 만들지 않는다
        setMessages((previous) => previous.filter((message) => message.id !== clientMessageId));
        setRestoreDraft((previous) => ({ id: (previous?.id ?? 0) + 1, text }));
        return;
      }
      setMessages((previous) => previous.map((message) =>
        message.id === clientMessageId ? { ...message, status: 'failed' } : message));
      setSendError(failure instanceof Error ? failure.message : '메시지를 보내지 못했어요. 말풍선 옆 재시도를 눌러주세요.');
    } finally {
      sendLock.current = false;
      setIsLoading(false);
    }
  };

  // state 반영을 기다리지 않고 첫 클릭에서 잠근다. 후속 입력은 큐에 넣지 않는다.
  const handleSendMessage = (text: string): boolean => {
    if (readOnly) return false;
    if (sendLock.current) { setShowSendNotice(true); return false; }
    if (isHistoryLoading || historyError || refreshLock.current || isQuotaExhausted || !text.trim()) return false;
    sendLock.current = true;
    void sendAcceptedMessage(text);
    return true;
  };

  // 재전송 핸들러
  const handleRetry = async (failedMsg: ChatMessage) => {
    if (readOnly) return;
    if (sendLock.current) { setShowSendNotice(true); return; }
    if (refreshLock.current || isQuotaExhausted) return;
    sendLock.current = true;
    setPendingReply({ id: `pending-${failedMsg.id}`, characterId: character.id,
      sender: 'ai', text: '', createdAt: new Date().toISOString(), status: 'sending', voiceState: 'none' });
    setIsLoading(true);
    setSendError(null);
    setMessages((previous) => previous.map((message) =>
      message.id === failedMsg.id ? { ...message, status: 'sending' } : message));
    try {
      const result = await sendWaitingForProactive(() => chatService.retryMessage(character.id, failedMsg.id),
        { isActive: () => isMounted.current });
      showSentReply(result);
      setIsLoading(false);
      await refreshMessages();
    } catch (err: any) {
      if (showBlockedNotice(err, failedMsg.id)) return;
      setMessages((previous) => previous.map((message) =>
        message.id === failedMsg.id ? { ...message, status: 'failed' } : message));
      // 재전송 중 숨겨짐: 말풍선은 실패 상태로 남기고 읽기 전용으로 바꾼다 (입력창 자리의 안내가 이유를 알려 준다)
      if (isCharacterHidden(err)) { markHidden(); return; }
      // 재전송 중 한도 초과: 말풍선은 실패 상태로 두고(잠금이 풀리면 다시 재전송) 잠금 안내만 보여 준다
      if (isUsageLimit(err)) return;
      setSendError(err?.message || '재전송에 실패했습니다. 다시 시도해주세요.');
    } finally {
      sendLock.current = false;
      setIsLoading(false);
    }
  };

  const handleLongPressMessage = async (msg: ChatMessage) => {
    try {
      const copied = await Clipboard.setStringAsync(msg.text);
      setCopyNotice(copied ? '메시지를 복사했어요.' : '메시지를 복사하지 못했어요. 다시 시도해주세요.');
    } catch {
      setCopyNotice('메시지를 복사하지 못했어요. 다시 시도해주세요.');
    }
  };

  const openRoomSettings = () => {
    Keyboard.dismiss();
    navigation.navigate('ChatRoomSettings', { characterId: character.id });
  };

  const openCinemaMenu = () => {
    Keyboard.dismiss();
    setCinemaMenuTop(0);
    cinemaHeaderRef.current?.measureInWindow((_x, y, _width, height) => setCinemaMenuTop(y + height));
  };

  // 음성 듣기 (S15P31C109-328). 버튼 → 음성 요청·준비 대기(chatService) → 재생. 같은 답변을 재생 중에 누르면 멈춘다
  // 재생기는 대화방에 하나만 두고, 다른 답변을 누르면 그 음성으로 바꾼다
  const voicePlayer = useAudioPlayer(null);
  const voiceVolume = useSavedVolume('chat-voice-volume', 100);
  useEffect(() => {
    if (voiceVolume.volume !== null) voicePlayer.volume = voiceVolume.volume / 100;
  }, [voicePlayer, voiceVolume.volume]);
  const voicePlayerStatus = useAudioPlayerStatus(voicePlayer);
  const [playingVoiceId, setPlayingVoiceId] = useState<string | null>(null);
  const voiceRequests = useRef(new Map<string, AbortController>());   // 준비를 기다리는 답변들. 화면을 떠나면 모두 멈춘다
  useEffect(() => {
    const requests = voiceRequests.current;
    return () => { requests.forEach((controller) => controller.abort()); requests.clear(); };
  }, []);
  useEffect(() => {
    if (voicePlayerStatus.didJustFinish || voicePlayerStatus.error) setPlayingVoiceId(null);
    if (voicePlayerStatus.error) showNotice('음성을 재생하지 못했어요. 다시 눌러 주세요.', { kind: 'error' });
  }, [voicePlayerStatus.didJustFinish, voicePlayerStatus.error]);

  const handlePlayAudio = async (msg: ChatMessage) => {
    if (msg.id === playingVoiceId) {
      voicePlayer.pause();
      setPlayingVoiceId(null);
      return;
    }
    if (msg.voiceState === 'generating' || voiceRequests.current.has(msg.id)) return;
    const setVoice = (voiceState: ChatMessage['voiceState']) =>
      setMessages((previous) => previous.map((m) => (m.id === msg.id ? { ...m, voiceState } : m)));
    // 이미 만든 음성은 서버가 바로 ready를 주므로 로딩을 보이지 않는다
    if (msg.voiceState !== 'ready') setVoice('generating');
    const controller = new AbortController();
    voiceRequests.current.set(msg.id, controller);
    try {
      const result = await chatService.requestAudioUrl(character.id, msg.id, controller.signal);
      if (controller.signal.aborted || !isMounted.current) return;
      setVoice(result.state);
      if (result.state === 'ready') {
        voicePlayer.replace(result.source);
        voicePlayer.play();
        setPlayingVoiceId(msg.id);
      } else {
        showNotice('음성을 만들지 못했어요. 다시 눌러 주세요.', { kind: 'error' });
      }
    } catch (failure) {
      // 화면을 떠났거나 로그아웃한 경우는 알리지 않는다
      if (controller.signal.aborted || !isMounted.current) return;
      if (failure instanceof ApiError && ['REQUEST_CANCELLED', 'SESSION_CHANGED'].includes(failure.code)) return;
      setVoice(msg.voiceState);
      // 숨긴 캐릭터는 이미 만든 음성만 들을 수 있다. 새 음성을 요청하면 409 CHARACTER_HIDDEN (405)
      if (isCharacterHidden(failure)) markHidden();
      showNotice(failure instanceof Error ? failure.message : '음성을 재생하지 못했습니다.', { kind: 'error' });
    } finally {
      voiceRequests.current.delete(msg.id);
    }
  };

  return (
    <KeyboardScreen
      style={styles.container}
    >
      <View ref={cinemaHeaderRef} collapsable={false} onTouchStart={isCinema ? () => Keyboard.dismiss() : undefined}>
        <AppHeader
        compact
        title={roomSettings.roomName}
        titleAccessory={(
          <CinemaBgmButton characterId={character.id} characterCode={character.code} bgmAvailable={character.bgmAvailable} menuVisible={cinemaMenuTop !== null}
            menuTop={cinemaMenuTop ?? 0} onCloseMenu={() => setCinemaMenuTop(null)}
            onOpenRoomSettings={openRoomSettings}>
            <VolumeSlider label="대사 음량" volume={voiceVolume.volume}
              onChange={(next) => { voicePlayer.volume = next / 100; }}
              onCommit={voiceVolume.saveVolume} />
          </CinemaBgmButton>
        )}
        textColor={colors.chatTitle}
        backgroundColor={colors.backgroundSecondary}
        onBack={() => navigation.goBack()}
        rightActions={[
          {
            icon: isCinema ? 'chat' : 'film',
            onPress: () => {
              Keyboard.dismiss();
              const nextMode = isCinema ? 'chat' : 'cinema';
              setViewMode(nextMode);
              void AsyncStorage.setItem(viewModeKey, nextMode).catch(() => {});
            },
            accessibilityLabel: isCinema ? '채팅 버전으로 전환' : '시네마 버전으로 전환',
          },
          {
            icon: 'search',
            onPress: () => setIsSearchVisible(true),
            accessibilityLabel: '대화 검색',
          },
          {
            icon: 'more-vertical',
            onPress: openCinemaMenu,
            accessibilityLabel: '채팅방 더보기',
          },
        ]}
      />
      </View>

      {isHistoryLoading ? <LoadingState message="대화를 불러오고 있어요…" /> : historyError ? (
        <ErrorState message={historyError} onRetry={reloadHistory} />
      ) : isCinema ? (
        <CinemaChatView
          textScale={textScale}
          key={`cinema-${character.id}`}
          character={character}
          user={user}
          messages={messages}
          isLoading={isLoading}
          isReplyDelayed={isReplyDelayed}
          onPlayAudio={handlePlayAudio}
          playingVoiceId={playingVoiceId}
          onLongPress={handleLongPressMessage}
          onRetry={handleRetry}
        />
      ) : (
        <View style={[styles.messageArea, { backgroundColor: roomSettings.backgroundColor }]}>
        {roomSettings.backgroundImageUri ? (
          <View style={StyleSheet.absoluteFill} pointerEvents="none">
            <Image
              source={{ uri: roomSettings.backgroundImageUri }}
              style={StyleSheet.absoluteFill}
              resizeMode="cover"
            />
          </View>
        ) : null}
        {/* 대화 메시지 목록 FlatList */}
        <FlatList
        ref={flatListRef}
        inverted
        data={[...displayedMessages].reverse()}
        keyExtractor={(item) => replyRowKeys.current.get(item.id) || item.id}
        renderItem={({ item, index }) => (
          <View>
          {(index === displayedMessages.length - 1 || new Date(displayedMessages[displayedMessages.length - index - 2].createdAt).toDateString() !== new Date(item.createdAt).toDateString()) && (
            <View style={styles.dateHeader}><View style={styles.datePill}>
              <Text style={styles.dateText}>{new Date(item.createdAt).toLocaleDateString('ko-KR', {
                year: 'numeric', month: 'long', day: 'numeric', weekday: 'long',
              })}</Text>
            </View></View>
          )}
          <MessageBubble
            textScale={textScale}
            message={item}
            character={character}
            onLongPress={handleLongPressMessage}
            onRetry={handleRetry}
            onPlayAudio={handlePlayAudio}
            // 숨긴 캐릭터는 프로필을 볼 수 없다 (상세가 404)
            onProfilePress={readOnly ? undefined : () => navigation.navigate('CharacterProfile', { characterId: character.id })}
            isHighlighted={item.id === highlightedMessageId}
            isPending={isLoading && item.id === pendingReply?.id}
            isReplyDelayed={isReplyDelayed}
            showVoice={!item.isBlockedNotice}
            isVoicePlaying={item.id === playingVoiceId}
          />
          </View>
        )}
        contentContainerStyle={styles.listContent}
        keyboardShouldPersistTaps="handled"
        keyboardDismissMode="none"
        ListEmptyComponent={<Text style={styles.emptyText}>첫 메시지를 보내 대화를 시작해보세요.</Text>}
        scrollEventThrottle={100}
        onEndReached={() => { void loadHistoryPage('older'); }}
        onEndReachedThreshold={0.15}
        ListHeaderComponent={nextCursor.current ? <TouchableOpacity onPress={() => { void loadHistoryPage('newer'); }}>
          <Text style={styles.emptyText}>{paging ? '불러오는 중…' : '이후 대화 더 보기'}</Text>
        </TouchableOpacity> : null}
        ListFooterComponent={previousCursor.current ? <TouchableOpacity onPress={() => { void loadHistoryPage('older'); }}>
          <Text style={styles.emptyText}>{paging ? '불러오는 중…' : '이전 대화 더 보기'}</Text>
        </TouchableOpacity> : <Text style={styles.aiDisclosure}>답변은 모두 AI가 생성한 내용이에요</Text>}
        onScrollBeginDrag={() => { followComposer.current = false; }}
        maintainVisibleContentPosition={{ minIndexForVisible: 0, autoscrollToTopThreshold: 80 }}
        onScroll={({ nativeEvent: { contentOffset } }) => {
          atBottom.current = followComposer.current || contentOffset.y < 24;
          setShowLatestButton(!atBottom.current);
          if (atBottom.current) setHasNewReply(false);
          if (contentOffset.y < 24) void loadHistoryPage('newer');
        }}
        onLayout={() => {
          // Inverted offset 0 anchors the final line above the composer, including keyboard resize.
          if ((followComposer.current || atBottom.current) && !pendingSearch.current && !highlightedMessageId) {
            flatListRef.current?.scrollToOffset({ offset: 0, animated: false });
          }
        }}
        onContentSizeChange={() => {
          if (pendingSearch.current) scrollToSearchResult();
          else if ((followComposer.current || atBottom.current) && !highlightedMessageId) flatListRef.current?.scrollToOffset({ offset: 0, animated: false });
        }}
        onScrollToIndexFailed={({ index, averageItemLength }) => {
          const request = pendingSearch.current;
          if (!request || request.attempts >= 4) return;
          request.attempts += 1;
          flatListRef.current?.scrollToOffset({ offset: averageItemLength * index, animated: false });
          if (searchScrollTimer.current) clearTimeout(searchScrollTimer.current);
          searchScrollTimer.current = setTimeout(scrollToSearchResult, 150);
        }}
        />
        {showLatestButton && !atBottom.current && !followComposer.current && <TouchableOpacity style={styles.newReply} onPress={scrollToLatest} hitSlop={7}
          accessibilityRole="button" accessibilityLabel={hasNewReply ? "새 답변으로 이동" : "최신 대화로 이동"}>
          <Icon name="chevron-down" size={24} color={colors.peachPrimary} />
        </TouchableOpacity>}
      </View>
      )}

      {refreshError && (
        <View style={styles.refreshNotice}>
          <Text style={styles.refreshText} accessibilityRole="alert">{refreshError}</Text>
          <TouchableOpacity
            onPress={retryRefresh}
            disabled={isRefreshing || isLoading}
            accessibilityRole="button"
            accessibilityLabel="다시 불러오기"
            accessibilityState={{ disabled: isRefreshing || isLoading, busy: isRefreshing }}
            style={styles.refreshButton}
          >
            <Text style={styles.refreshButtonText}>{isRefreshing ? '불러오는 중…' : '다시 불러오기'}</Text>
          </TouchableOpacity>
        </View>
      )}
      {sendError && <Text style={styles.sendError} accessibilityRole="alert">{sendError}</Text>}
      {/* 둥근 Capsule 형태의 입력창 */}
      <ChatInput
        textScale={textScale}
        enterToSend={chatPreferences.enterToSend}
        draftKey={`${user.id}:${character.id}`}
        onComposerActivity={handleComposerActivity}
        onSend={handleSendMessage}
        isLoading={isLoading}
        disabled={readOnly || isHistoryLoading || !!historyError || isQuotaExhausted}
        sendDisabled={isRefreshing}
        onSendBlocked={() => setShowSendNotice(true)}
        remainingQuota={quota?.remaining}
        restoreDraft={restoreDraft}
        // 숨긴 캐릭터(405): 입력창 자리에 안내만 둔다. 쓰던 초안은 숨김이 풀리면 그대로 돌아온다
        // 오늘 대화 횟수 소진: 입력창 자리에 안내. Max는 더 올릴 플랜이 없어 안내만 한다
        lockedNotice={readOnly ? { message: HIDDEN_CHARACTER_NOTICE } : isQuotaExhausted ? {
          message: '내일 0시부터 대화할 수 있어요',
          ...(quota?.planCode !== 'MAX' && { actionTitle: '플랜 보기', onAction: () => navigation.navigate('Subscription') }),
        } : undefined}
      />

      <SlideDownNotice
        visible={showSendNotice}
        onHidden={() => setShowSendNotice(false)}
        message="답장을 기다리고 있어요. 다음 메시지는 미리 작성할 수 있어요."
      />

      <SlideDownNotice
        visible={copyNotice !== null}
        kind={copyNotice === '메시지를 복사했어요.' ? 'success' : 'error'}
        onHidden={() => setCopyNotice(null)}
        message={copyNotice || ''}
      />

      <ChatSearchModal
        key={`search-${character.id}`}
        visible={isSearchVisible}
        characterName={character.name}
        userName={user.name}
        characterId={character.id}
        onSelect={selectSearchResult}
        onClose={() => setIsSearchVisible(false)}
      />

      {/* 대화 50번마다 받는 포토카드 획득 알림 (S15P31C109-382) */}
      <PhotocardDialog
        card={acquiredPhotocard}
        title="포토카드를 얻었어요!"
        onClose={() => setAcquiredPhotocard(null)}
        onOpenAlbum={() => {
          setAcquiredPhotocard(null);
          navigation.navigate('PhotocardAlbum');
        }}
      />

    </KeyboardScreen>
  );
};

const styles = StyleSheet.create({
  aiDisclosure: { paddingHorizontal: spacing.lg, paddingVertical: spacing.lg, color: colors.textSecondary, fontSize: fontSize.xs, lineHeight: 18, textAlign: 'center' },
  container: {
    flex: 1,
    backgroundColor: colors.background,
  },
  messageArea: { flex: 1 },
  dateHeader: {
    alignItems: 'center',
    marginVertical: spacing.sm,
  },
  datePill: {
    backgroundColor: colors.surfaceGlass,
    paddingHorizontal: 18,
    paddingVertical: 7,
    borderRadius: 18,
  },
  dateText: {
    fontSize: fontSize.caption,
    color: colors.textSecondary,
    fontWeight: fontWeight.medium,
  },
  listContent: {
    paddingVertical: spacing.sm,
  },
  emptyText: { padding: spacing.xxl, textAlign: 'center', color: colors.textSecondary },
  refreshNotice: { flexDirection: 'row', alignItems: 'center', flexWrap: 'wrap',
    paddingHorizontal: spacing.lg, backgroundColor: colors.backgroundSecondary },
  refreshText: { flexShrink: 1, color: colors.textSecondary, fontSize: fontSize.sm },
  refreshButton: { minHeight: 44, justifyContent: 'center', paddingHorizontal: spacing.sm },
  refreshButtonText: { color: colors.peachPrimary, fontSize: fontSize.sm, fontWeight: fontWeight.semibold },
  sendError: { paddingHorizontal: spacing.lg, paddingVertical: spacing.sm, color: colors.error, backgroundColor: colors.backgroundSecondary, fontSize: fontSize.xs },
  newReply: { position: 'absolute', right: spacing.lg, bottom: spacing.sm, width: 44, height: 44,
    alignItems: 'center', justifyContent: 'center', borderRadius: 22,
    backgroundColor: colors.bubbleAiBg, borderWidth: 1, borderColor: colors.peachBorder },
});

export default ChatRoomScreen;
