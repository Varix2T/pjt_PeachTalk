import { Text } from './AppText';
import React from 'react';
import {
  ActivityIndicator,
  View,
  StyleSheet,
  TouchableOpacity,
  useWindowDimensions,
} from 'react-native';
import { ChatMessage } from '../../types/chat';
import { Character } from '../../types/character';
import { colors } from '../../theme/colors';
import { spacing } from '../../theme/spacing';
import { fontSize, fontWeight } from '../../theme/typography';
import { ReplyPendingIndicator } from '../chat/ReplyPendingIndicator';
import { EventLinkButton, EventNoticeBadge } from '../chat/EventNotice';
import { Avatar } from './Avatar';
import { Icon } from './Icon';

interface MessageBubbleProps {
  message: ChatMessage;
  character: Character;
  onLongPress?: (message: ChatMessage) => void;
  onRetry?: (message: ChatMessage) => void;
  onPlayAudio?: (message: ChatMessage) => void;
  onProfilePress?: () => void;
  isHighlighted?: boolean;
  isPending?: boolean;
  isReplyDelayed?: boolean;
  textScale?: number;
  showVoice?: boolean;        // AI 답변의 음성 버튼을 보일지 (차단 안내처럼 서버 답변이 아닌 말풍선은 false)
  isVoicePlaying?: boolean;   // 이 답변의 음성이 지금 재생 중인지 (재생기는 대화방 화면이 가진다)
}

/**
 * AI 답변 음성 버튼 (S15P31C109-328). 말풍선 밖 우측 하단, 시간 위에 아이콘만 둔다.
 * 상태마다 모양을 다르게 해서 글자 없이 구분한다 (화면 디자인은 313에서 다듬는다)
 *   none       회색 스피커          아직 만들지 않음. 누르면 만든다 (오늘 음성 한도 1회)
 *   generating 분홍 로딩, 누를 수 없음 만드는 중
 *   ready      분홍 배경 + 스피커    바로 재생 (다시 들어도 한도를 쓰지 않음)
 *   재생 중     분홍 배경 + 일시정지  누르면 멈춘다
 *   failed     빨간 다시 시도 화살표 누르면 다시 만든다
 */
const VoiceButton: React.FC<{ message: ChatMessage; isPlaying: boolean; onPress: () => void }> = ({ message, isPlaying, onPress }) => {
  const state = message.voiceState;
  const label = isPlaying ? '음성 재생 멈추기'
    : state === 'generating' ? '음성 준비 중'
    : state === 'failed' ? '음성 다시 시도'
    : '음성 듣기';
  return (
    <TouchableOpacity
      style={[styles.voiceButton, (state === 'ready' || isPlaying) && styles.voiceButtonReady]}
      onPress={onPress}
      disabled={state === 'generating'}
      hitSlop={8}
      activeOpacity={0.6}
      accessibilityRole="button"
      accessibilityLabel={label}
      accessibilityState={{ busy: state === 'generating', disabled: state === 'generating' }}
    >
      {state === 'generating' ? <ActivityIndicator size="small" color={colors.peachPrimary} />
        : isPlaying ? <Icon name="pause" size={14} color={colors.peachPrimary} />
        : state === 'failed' ? <Icon name="refresh" size={16} color={colors.error} />
        : <Icon name="volume" size={16} color={state === 'ready' ? colors.peachPrimary : colors.textSecondary} />}
    </TouchableOpacity>
  );
};

const formatBubbleTime = (isoString: string): string => {
  try {
    const date = new Date(isoString);
    const hours = date.getHours();
    const minutes = date.getMinutes().toString().padStart(2, '0');
    const period = hours < 12 ? '오전' : '오후';
    const displayHours = hours % 12 === 0 ? 12 : hours % 12;
    return `${period} ${displayHours}:${minutes}`;
  } catch {
    return '';
  }
};

export const MessageBubble: React.FC<MessageBubbleProps> = ({
  message,
  character,
  onLongPress,
  onRetry,
  onPlayAudio,
  onProfilePress,
  isHighlighted = false,
  isPending = false,
  isReplyDelayed = false,
  textScale = 1,
  showVoice = true,
  isVoicePlaying = false,
}) => {
  const isAi = message.sender === 'ai';
  // 관리자가 등록한 캐릭터 이벤트 공지 (419): 말풍선 위 공지 표시, 링크 버튼, 음성 버튼 없음
  const event = isAi && !isPending ? message.event ?? null : null;
  const { width } = useWindowDimensions();
  // Both senders get the same text width, reserving avatar and timestamp space explicitly.
  const bubbleMaxWidth = Math.max(80, width - spacing.lg - spacing.sm - 42 - spacing.sm - 48);
  const wrapperMaxWidth = width - spacing.lg - spacing.sm - (isAi ? 42 + spacing.sm : 0);
  const timeText = formatBubbleTime(message.createdAt);

  return (
    <View
      style={[
        styles.rowContainer,
        isAi ? styles.rowAi : styles.rowUser,
      ]}
    >
      {/* AI 아바타 */}
      {isAi && (
        <TouchableOpacity
          style={styles.avatarWrapper}
          onPress={onProfilePress}
          // 프로필을 열 수 없는 캐릭터(숨긴 캐릭터, 405)는 누를 수 없는 사진으로 둔다
          disabled={!onProfilePress}
          activeOpacity={0.7}
          accessibilityRole={onProfilePress ? 'button' : 'image'}
          accessibilityLabel={onProfilePress ? `${character.name} 프로필 보기` : `${character.name} 사진`}
        >
          <Avatar
            size={42}
            name={character.name}
            imageUrl={character.profileImageUrl}
            backgroundColor={colors.backgroundTertiary}
            textColor={character.themeColor}
          />
        </TouchableOpacity>
      )}

      {/* 메시지 영역 */}
      <View style={[styles.bubbleWrapper, { maxWidth: wrapperMaxWidth }, isAi ? styles.bubbleWrapperAi : styles.bubbleWrapperUser]}>
        {isAi && (
          <Text style={styles.aiSenderName}>
            {character.name}
          </Text>
        )}
        {event && <EventNoticeBadge />}

        <View style={styles.bubbleRow}>
          {/* 유저 메시지 타임스탬프 및 전송 실패 안내 (좌측) */}
          {!isAi && (
            <View style={styles.userMetaContainer}>
              {message.status === 'failed' && (
                <TouchableOpacity
                  style={styles.retryButton}
                  onPress={() => onRetry && onRetry(message)}
                  activeOpacity={0.7}
                >
                  <Icon name="refresh" size={12} color={colors.error} />
                  <Text style={styles.retryText}>재시도</Text>
                </TouchableOpacity>
              )}
              {message.status === 'sent' && (
                <Text style={styles.timeText}>{timeText}</Text>
              )}
            </View>
          )}

          {/* 말풍선 본문 */}
          <TouchableOpacity
            activeOpacity={0.85}
            disabled={isPending}
            onLongPress={() => !isPending && onLongPress && onLongPress(message)}
            delayLongPress={300}
            style={[
              styles.bubble,
              { maxWidth: bubbleMaxWidth },
              isAi ? styles.bubbleAi : styles.bubbleUser,
              event && styles.bubbleEvent,
              message.status === 'failed' && styles.bubbleFailed,
              isHighlighted && styles.bubbleHighlighted,
            ]}
          >
            {isPending ? <ReplyPendingIndicator characterName={character.name} delayed={isReplyDelayed} /> : <Text
              preserveEmoji
              textBreakStrategy="highQuality"
              lineBreakStrategyIOS="hangul-word"
              android_hyphenationFrequency="none"
              style={[
                styles.messageText,
                { fontSize: styles.messageText.fontSize * textScale, lineHeight: styles.messageText.lineHeight * textScale },
                isAi ? styles.messageTextAi : styles.messageTextUser,
              ]}
            >
              {message.text}
            </Text>}
            {/* 공지 링크는 말풍선 안 본문 아래에 둔다 (누르면 링크, 길게 누르면 말풍선 메뉴) */}
            {event && <EventLinkButton event={event} />}

            {/* 음성 메시지 플레이어 슬롯 (AI 메시지일 때) */}
            {/* 정책 확정 전 임시 숨김. 확정 후 주석을 해제합니다.
{isAi && message.voiceState !== 'none' && (
              <TouchableOpacity
                style={[
                  styles.audioPill,
                  message.voiceState === 'ready' && styles.audioPillReady,
                  message.voiceState === 'failed' && styles.audioPillFailed,
                ]}
                onPress={() => onPlayAudio && onPlayAudio(message)}
                disabled={message.voiceState === 'generating'}
                activeOpacity={0.7}
              >
                {message.voiceState === 'generating' && (
                  <>
                    <ActivityIndicator size="small" color={colors.peachPrimary} style={{ marginRight: 6 }} />
                    <Text style={styles.audioTextGenerating}>음성 생성 중...</Text>
                  </>
                )}
                {message.voiceState === 'ready' && (
                  <>
                    <Icon name="volume" size={15} color={colors.peachPrimary} />
                    <Text style={styles.audioTextReady}>
                      음성 듣기 {message.audioDurationSec ? `(${message.audioDurationSec}초)` : ''}
                    </Text>
                  </>
                )}
                {message.voiceState === 'failed' && (
                  <>
                    <Icon name="volume-mute" size={14} color={colors.error} />
                    <Text style={styles.audioTextFailed}>음성 준비 실패</Text>
                  </>
                )}
              </TouchableOpacity>
            )}
            */}
          </TouchableOpacity>

          {/* AI 메시지 타임스탬프 (우측) */}
          {isAi && !isPending && (
            <View style={styles.aiMetaContainer}>
              {/* 공지는 관리자 문구라 음성으로 만들지 않는다 (서버도 400) */}
              {showVoice && onPlayAudio && !event && <VoiceButton message={message} isPlaying={isVoicePlaying} onPress={() => onPlayAudio(message)} />}
              <Text style={styles.timeText}>{timeText}</Text>
            </View>
          )}
        </View>
      </View>
    </View>
  );
};

const styles = StyleSheet.create({
  rowContainer: {
    marginVertical: spacing.sm,
    paddingLeft: spacing.lg,
    paddingRight: spacing.sm,
    flexDirection: 'row',
  },
  rowAi: {
    justifyContent: 'flex-start',
  },
  rowUser: {
    justifyContent: 'flex-end',
  },
  avatarWrapper: {
    marginRight: spacing.sm,
    alignSelf: 'flex-start',
    marginTop: 2,
  },
  bubbleWrapper: {
    flexShrink: 1,
  },
  bubbleWrapperAi: {
    alignItems: 'flex-start',
  },
  bubbleWrapperUser: {
    alignItems: 'flex-end',
  },
  aiSenderName: {
    fontSize: fontSize.sm,
    color: colors.chatTitle,
    marginBottom: spacing.xs,
    fontWeight: fontWeight.semibold,
  },
  bubbleRow: {
    flexDirection: 'row',
    alignItems: 'flex-end',
    maxWidth: '100%',
  },
  bubble: {
    paddingLeft: spacing.md,
    paddingRight: spacing.sm,
    paddingVertical: spacing.md + 2,
    borderRadius: 24,
    borderWidth: 1,
    borderColor: 'transparent',
    flexShrink: 0,
  },
  bubbleAi: {
    backgroundColor: colors.bubbleAiBg,
    borderTopLeftRadius: 6,
    borderWidth: 1,
    borderColor: colors.white,
  },
  bubbleUser: {
    backgroundColor: colors.bubbleUserBg,
    borderWidth: 0,
    borderColor: 'transparent',
    borderTopRightRadius: 24,
  },
  // 이벤트 공지 말풍선: 캐릭터 대화와 구분되게 분홍 테두리
  bubbleEvent: {
    borderColor: colors.peachBorder,
  },
  bubbleFailed: {
    borderColor: colors.error,
    borderWidth: 1,
  },
  bubbleHighlighted: { borderWidth: 2, borderColor: colors.peachPrimary, backgroundColor: colors.peachLight },
  messageText: {
    fontSize: fontSize.base,
    lineHeight: 24,
    letterSpacing: -0.2,
  },
  messageTextAi: {
    color: colors.bubbleAiText,
  },
  messageTextUser: {
    color: colors.bubbleUserText,
  },
  aiMetaContainer: {
    flexShrink: 0,
    marginLeft: spacing.xs,
    marginBottom: 2,
  },
  // 시간 위 음성 아이콘 버튼 (VoiceButton)
  voiceButton: {
    width: 26,
    height: 26,
    borderRadius: 13,
    alignItems: 'center',
    justifyContent: 'center',
    marginBottom: 2,
  },
  voiceButtonReady: {
    backgroundColor: colors.peachLight,
  },
  userMetaContainer: {
    flexShrink: 0,
    marginRight: spacing.xs,
    alignItems: 'flex-end',
    marginBottom: 2,
  },
  timeText: {
    fontSize: 10,
    color: colors.textSecondary,
    minWidth: 44,
  },
  retryButton: {
    flexDirection: 'row',
    alignItems: 'center',
    marginBottom: 2,
    paddingHorizontal: 4,
    paddingVertical: 1,
    backgroundColor: colors.errorLight,
    borderRadius: 4,
  },
  retryText: {
    fontSize: 10,
    color: colors.error,
    fontWeight: fontWeight.bold,
    marginLeft: 2,
  },
  audioPill: {
    flexDirection: 'row',
    alignItems: 'center',
    marginTop: spacing.xs + 2,
    paddingHorizontal: spacing.md,
    paddingVertical: 7,
    minHeight: 36,
    backgroundColor: colors.card,
    borderRadius: 20,
    alignSelf: 'flex-start',
    borderWidth: 1,
    borderColor: colors.borderLight,
  },
  audioPillReady: {
    borderColor: colors.peachBorder,
    backgroundColor: colors.peachLight,
  },
  audioPillFailed: {
    borderColor: colors.errorLight,
    backgroundColor: colors.errorLight,
  },
  audioTextReady: {
    fontSize: fontSize.xs,
    fontWeight: fontWeight.semibold,
    color: colors.peachPrimary,
    marginLeft: 4,
  },
  audioTextGenerating: {
    fontSize: fontSize.xs,
    color: colors.textSecondary,
  },
  audioTextFailed: {
    fontSize: fontSize.xs,
    color: colors.error,
    marginLeft: 4,
  },
});

export default MessageBubble;
