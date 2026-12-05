import { Text } from './AppText';
import React from 'react';
import { View, StyleSheet, TouchableOpacity } from 'react-native';
import { Character } from '../../types/character';
import { ChatMessage } from '../../types/chat';
import { colors } from '../../theme/colors';
import { spacing } from '../../theme/spacing';
import { fontSize, fontWeight } from '../../theme/typography';
import { Avatar } from './Avatar';

interface ChatListItemProps {
  character: Character;
  roomName?: string;
  lastMessage?: ChatMessage;
  unreadCount?: number;
  onPress: () => void;
  // 없으면 아바타를 눌러도 아무 일도 없다 (숨긴 캐릭터, 405)
  onProfilePress?: () => void;
}

// 관리자가 숨긴 캐릭터의 대화방 표시 (S15P31C109-405). 회원에게는 "숨김" 대신 이 말을 쓴다
export const ENDED_CHAT_LABEL = '대화 종료';

const formatChatTime = (isoString?: string): string => {
  if (!isoString) return '';
  const date = new Date(isoString);
  const hours = date.getHours();
  const minutes = date.getMinutes().toString().padStart(2, '0');
  const period = hours < 12 ? '오전' : '오후';
  const displayHours = hours % 12 === 0 ? 12 : hours % 12;
  return `${period} ${displayHours}:${minutes}`;
};

export const ChatListItem: React.FC<ChatListItemProps> = ({
  character,
  roomName,
  lastMessage,
  unreadCount = 0,
  onPress,
  onProfilePress,
}) => {
  const previewText = lastMessage?.text || character.initialMessage;
  const timeText = lastMessage?.createdAt
    ? formatChatTime(lastMessage.createdAt)
    : '오늘';
  const ended = character.hidden === true;

  return (
    <View style={styles.container}>
      <TouchableOpacity
        onPress={onProfilePress}
        disabled={!onProfilePress}
        activeOpacity={0.7}
        accessibilityRole={onProfilePress ? 'button' : 'image'}
        accessibilityLabel={onProfilePress ? `${character.name} 프로필 보기` : `${character.name} 사진`}
      >
        <Avatar
          size={64}
          name={character.name}
          imageUrl={character.profileImageUrl}
          backgroundColor={colors.backgroundTertiary}
          textColor={character.themeColor}
        />
      </TouchableOpacity>

      <TouchableOpacity
        style={styles.contentContainer}
        onPress={onPress}
        activeOpacity={0.7}
        accessibilityRole="button"
        accessibilityLabel={`${character.name} 대화방 열기${ended ? `, ${ENDED_CHAT_LABEL}` : ''}`}
        accessibilityHint={[
          unreadCount > 0 ? `안 읽은 메시지 ${unreadCount}개` : null,
          ended ? '지난 대화만 볼 수 있어요' : null,
        ].filter(Boolean).join(', ') || undefined}
      >
        <View style={styles.topRow}>
          <Text style={styles.characterName} numberOfLines={1}>{roomName || character.name}</Text>
          {ended && (
            <View style={styles.endedPill}>
              <Text style={styles.endedText}>{ENDED_CHAT_LABEL}</Text>
            </View>
          )}
          <Text style={styles.timeText}>{timeText}</Text>
        </View>

        <View style={styles.bottomRow}>
          <Text preserveEmoji style={styles.previewText} numberOfLines={1}>
            {previewText}
          </Text>
          {unreadCount > 0 && (
            <View style={styles.unreadPill}>
              <Text style={styles.unreadText}>{`+${unreadCount}`}</Text>
            </View>
          )}
        </View>
      </TouchableOpacity>
    </View>
  );
};

const styles = StyleSheet.create({
  container: {
    flexDirection: 'row',
    alignItems: 'center',
    minHeight: 108,
    paddingVertical: spacing.xl + 2,
    paddingHorizontal: spacing.lg,
    backgroundColor: colors.background,
    borderBottomWidth: StyleSheet.hairlineWidth,
    borderBottomColor: colors.borderLight,
  },
  contentContainer: {
    flex: 1,
    marginLeft: spacing.lg,
    justifyContent: 'center',
  },
  topRow: {
    flexDirection: 'row',
    justifyContent: 'space-between',
    alignItems: 'center',
    marginBottom: spacing.xs,
  },
  characterName: {
    flex: 1,
    marginRight: spacing.sm,
    fontSize: fontSize.title,
    fontWeight: fontWeight.bold,
    color: colors.chatTitle,
  },
  timeText: {
    fontSize: fontSize.sm,
    color: colors.textMuted,
  },
  endedPill: {
    backgroundColor: colors.backgroundTertiary,
    borderRadius: 10,
    paddingHorizontal: 8,
    paddingVertical: 2,
    marginRight: spacing.sm,
    flexShrink: 0,
  },
  endedText: {
    fontSize: 12,
    fontWeight: '700',
    color: colors.textSecondary,
  },
  bottomRow: {
    flexDirection: 'row',
    alignItems: 'center',
    justifyContent: 'space-between',
  },
  previewText: {
    flex: 1,
    fontSize: fontSize.sm,
    color: colors.textSecondary,
    marginRight: spacing.sm,
  },
  unreadPill: {
    backgroundColor: colors.peachPrimary,
    borderRadius: 12,
    minWidth: 30,
    height: 24,
    justifyContent: 'center',
    alignItems: 'center',
    paddingHorizontal: 8,
    flexShrink: 0,
  },
  unreadText: {
    color: '#FFFFFF',
    fontSize: 12,
    fontWeight: '700',
  },
});

export default ChatListItem;
