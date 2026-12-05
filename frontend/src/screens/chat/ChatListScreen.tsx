import { Text } from '../../components/common/AppText';
import React, { useState, useCallback, useRef } from 'react';
import { useFocusEffect } from '@react-navigation/native';
import {
  View,
  StyleSheet,
  ScrollView,
  RefreshControl,
  AppState,
} from 'react-native';
import { useApp } from '../../state/AppContext';
import { useNavigation } from '../../navigation/NavigationContext';
import { chatService } from '../../services/chatService';
import type { CharacterId } from '../../types/character';
import type { ChatSession } from '../../types/chat';
import { colors } from '../../theme/colors';
import { spacing } from '../../theme/spacing';
import { fontSize, fontWeight } from '../../theme/typography';
import { AppHeader } from '../../components/common/AppHeader';
import { ChatListItem } from '../../components/common/ChatListItem';

export const ChatListScreen: React.FC = () => {
  const { characters, chatRoomSettings, hiddenChatIds, findCharacter, applyChatSessions } = useApp();
  const navigation = useNavigation();

  const [sessions, setSessions] = useState<ChatSession[]>([]);
  const [isRefreshing, setIsRefreshing] = useState(false);
  const [loadError, setLoadError] = useState<string | null>(null);
  const latestRequest = useRef(0);
  const activeRequests = useRef(0);

  // 진입 조회와 새로고침이 같은 순번을 사용해 최신 요청만 화면 상태를 바꾼다.
  const loadLatestMessages = useCallback(async (refreshing = false) => {
    const request = ++latestRequest.current;
    activeRequests.current++;
    setIsRefreshing(refreshing);
    try {
      const nextSessions = await chatService.getChats();
      if (request !== latestRequest.current) return;
      setSessions(nextSessions);
      // 관리자가 숨긴 캐릭터(404·405)는 캐릭터 목록에 없으므로 이 응답의 이름·사진으로 공통 상태에 넣어 둔다
      applyChatSessions(nextSessions, true);
      setLoadError(null);
    } catch {
      if (request === latestRequest.current) setLoadError('대화 목록을 불러오지 못했어요. 아래로 당겨 다시 시도해주세요.');
    } finally {
      activeRequests.current--;
      if (request === latestRequest.current) setIsRefreshing(false);
    }
  }, []);

  useFocusEffect(useCallback(() => {
    void loadLatestMessages();
    const refreshWhenActive = (state = AppState.currentState) => {
      if (state === 'active' && activeRequests.current === 0) void loadLatestMessages();
    };
    const timer = setInterval(refreshWhenActive, 5000);
    const subscription = AppState.addEventListener('change', refreshWhenActive);
    return () => {
      latestRequest.current++;
      clearInterval(timer);
      subscription.remove();
    };
  }, [characters, loadLatestMessages]));

  const onRefresh = () => loadLatestMessages(true);

  const handleOpenChat = (charId: CharacterId) => {
    navigation.navigate('ChatRoom', { characterId: charId });
  };

  return (
    <View style={styles.container}>
      <AppHeader title="채팅" style={styles.header} />

      <ScrollView
        style={styles.scrollView}
        alwaysBounceVertical
        refreshControl={
          <RefreshControl
            refreshing={isRefreshing}
            onRefresh={onRefresh}
            tintColor={colors.peachPrimary}
          />
        }
      >
        {loadError && <Text style={styles.errorText} accessibilityRole="alert">{loadError}</Text>}
        <View style={styles.listContainer}>
          {sessions.map((session) => {
            // 숨긴 캐릭터의 대화방도 남겨 "대화 종료"로 보여 준다 (405). 어느 쪽에도 없는 캐릭터만 뺀다
            const char = findCharacter(session.characterId);
            if (!char || hiddenChatIds.includes(char.id)) return null;
            return (
            <ChatListItem
              key={char.id}
              character={char}
              roomName={chatRoomSettings[char.id]?.roomName || char.name}
              lastMessage={session.lastMessage}
              unreadCount={session.unreadCount}
              onPress={() => handleOpenChat(char.id)}
              // 숨긴 캐릭터는 프로필을 볼 수 없다 (상세가 404)
              onProfilePress={char.hidden ? undefined : () => navigation.navigate('CharacterProfile', { characterId: char.id })}
            />
            );
          })}
        </View>
      </ScrollView>
    </View>
  );
};

const styles = StyleSheet.create({
  container: {
    flex: 1,
    backgroundColor: colors.background,
  },
  scrollView: {
    flex: 1,
  },
  header: {
    minHeight: 64,
    paddingVertical: spacing.sm,
    paddingHorizontal: spacing.lg,
  },
  listContainer: {
    backgroundColor: colors.background,
  },
  errorText: { padding: spacing.lg, color: colors.error, fontSize: fontSize.sm },
});

export default ChatListScreen;
