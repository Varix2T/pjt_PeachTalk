import { Text } from '../common/AppText';
import React, { useState } from 'react';
import { ActivityIndicator, Image, Keyboard, Pressable, ScrollView, StyleSheet, TextInput, TouchableOpacity, View } from 'react-native';
import type { Character } from '../../types/character';
import type { ChatMessage } from '../../types/chat';
import type { UserProfile } from '../../types/user';
import { colors } from '../../theme/colors';
import { CharacterImage } from '../common/CharacterImage';
import { ReplyPendingIndicator } from './ReplyPendingIndicator';
import { EventLinkButton, EventNoticeBadge } from './EventNotice';
import { CinemaSceneFade } from './CinemaSceneFade';
import { CinemaCharacterPortrait } from './CinemaCharacterPortrait';
import { getCinemaPresentation, CINEMA_EXPRESSION_KEYS } from '../../assets/cinemaCharacters';
import { Icon } from '../common/Icon';

interface CinemaChatViewProps {
  character: Character;
  user: UserProfile;
  messages: ChatMessage[];
  isLoading: boolean;
  isReplyDelayed?: boolean;
  onPlayAudio: (message: ChatMessage) => void;
  playingVoiceId?: string | null;
  onLongPress: (message: ChatMessage) => void;
  onRetry: (message: ChatMessage) => void;
  textScale?: number;
}

export const CinemaChatView: React.FC<CinemaChatViewProps> = ({ character, user, messages, isLoading, isReplyDelayed, onPlayAudio, playingVoiceId, onLongPress, onRetry, textScale = 1 }) => {
  // Keep a message ID so returning to this view and newly arriving replies show the latest dialogue.
  const latestId = messages[messages.length - 1]?.id;
  const [selection, setSelection] = useState<{ id: string; latestId: string | undefined }>();
  const activeId = selection?.latestId === latestId ? selection?.id : undefined;
  const presentation = getCinemaPresentation(character.code || character.id);
  const backgroundSource = presentation?.roomBackground;
  const [sceneHeight, setSceneHeight] = useState(600);
  const [backdropSize, setBackdropSize] = useState({ width: 0, height: 0 });

  const foundIndex = messages.findIndex((message) => message.id === activeId);
  const index = foundIndex >= 0 ? foundIndex : messages.length - 1;
  const message = messages[index];
  // 사용자 대사나 감정 없는 응답에서는 해당 시점까지의 마지막 AI 표정을 유지한다.
  let expression = 0;
  for (let i = index; i >= 0; i--) {
    const candidate = messages[i];
    if (candidate.sender !== 'ai' || candidate.status !== 'sent') continue;
    const match = CINEMA_EXPRESSION_KEYS.findIndex(key => key === candidate.emotion);
    if (match < 0) continue;
    expression = match;
    break;
  }
  const isAi = isLoading || message?.sender !== 'user';
  const canGoBack = index > 0;
  const canGoNext = index >= 0 && index < messages.length - 1;
  const isVoicePending = message?.voiceState === 'generating';
  const isVoicePlaying = Boolean(message && message.id === playingVoiceId);
  // 캐릭터 이벤트 공지(419)는 공지 표시와 링크 버튼을 붙이고 음성 버튼은 두지 않는다
  const event = !isLoading && message?.sender === 'ai' ? message.event ?? null : null;
  const voiceMessage = !isLoading && !event && message?.sender === 'ai' && message.status === 'sent' && /^\d+$/.test(message.id)
    ? message : undefined;
  const compact = sceneHeight < 260;
  const tiny = sceneHeight < 160;

  return (
    <View style={[styles.scene, { backgroundColor: presentation?.backgroundColor || character.themeColor }]}
      onTouchStart={() => Keyboard.dismiss()}
      onLayout={({ nativeEvent: { layout } }) => {
        setSceneHeight(layout.height);
        // Android는 keyboardDidShow 전에 화면이 줄어들 수 있어 입력 포커스도 확인한다.
        const isEditing = Keyboard.isVisible() || TextInput.State.currentlyFocusedInput() != null;
        setBackdropSize(previous => {
          const height = isEditing && previous.width === layout.width
            ? Math.max(previous.height, layout.height) : layout.height;
          return previous.width === layout.width && previous.height === height
            ? previous : { width: layout.width, height };
        });
      }}>
      <View style={[styles.backdrop, backdropSize.height > 0 ? { height: backdropSize.height } : { bottom: 0 }]} pointerEvents="none">
        {backgroundSource && <Image source={backgroundSource} style={StyleSheet.absoluteFill} resizeMode="cover" />}
        {presentation ? <CinemaCharacterPortrait key={character.id} characterId={character.code || character.id} characterName={character.name}
          expression={expression} reactionKey={message?.sender === 'ai' ? message.id : undefined} />
          : <CharacterImage character={character} style={styles.portrait} accessibilityLabel={`${character.name} 시네마 이미지`} />}
        <CinemaSceneFade width={backdropSize.width} height={backdropSize.height} />
      </View>

      <View style={[styles.dialogueWrap, compact && styles.dialogueWrapCompact]}>
        <View style={[styles.speaker, isAi ? styles.aiSpeaker : styles.userSpeaker]}>
          <Text style={styles.speakerName}>{isAi ? character.name : user.name}</Text>
          {event && <EventNoticeBadge tone="dark" />}
          {voiceMessage && (
            <TouchableOpacity
              style={styles.speakerVoiceButton}
              hitSlop={8}
              onPress={() => onPlayAudio(voiceMessage)}
              disabled={isVoicePending}
              accessibilityRole="button"
              accessibilityState={{ disabled: isVoicePending, busy: isVoicePending }}
              accessibilityLabel={isVoicePending ? '시네마 대사 음성 준비 중' : isVoicePlaying ? '시네마 대사 음성 멈추기' : voiceMessage.voiceState === 'failed' ? '시네마 대사 음성 다시 시도' : '시네마 대사 음성 듣기'}
            >
              {isVoicePending ? <ActivityIndicator size="small" color={colors.white} /> : <Icon name={isVoicePlaying ? 'pause' : voiceMessage.voiceState === 'failed' ? 'volume-mute' : 'volume'} size={17} color={colors.white} />}
            </TouchableOpacity>
          )}
        </View>
        <View style={[styles.dialogueCard, !isAi && styles.userDialogueCard, compact && styles.dialogueCardCompact]}>
          <ScrollView
            key={message?.id || 'empty'}
            style={{ maxHeight: compact ? Math.max(24, sceneHeight - (tiny ? 64 : 120)) : Math.min(120, sceneHeight * 0.18) }}
            contentContainerStyle={styles.dialogueContent}
            showsVerticalScrollIndicator
            keyboardShouldPersistTaps="handled"
          >
            {isLoading ? <ReplyPendingIndicator characterName={character.name} delayed={isReplyDelayed} /> : <Pressable onLongPress={() => message && onLongPress(message)} delayLongPress={350} accessibilityLabel="시네마 대사">
              <Text preserveEmoji style={[styles.dialogueText, { fontSize: styles.dialogueText.fontSize * textScale, lineHeight: styles.dialogueText.lineHeight * textScale }]} accessibilityLiveRegion="polite">
                {message?.text || '대화를 시작해 보세요.'}
              </Text>
            </Pressable>}
            {event && <EventLinkButton event={event} />}
          </ScrollView>
          {message?.status === 'failed' && (
            <TouchableOpacity style={styles.retry} onPress={() => onRetry(message)} accessibilityRole="button" accessibilityLabel="메시지 재전송">
              <Icon name="refresh" color={colors.error} size={15} />
              <Text style={styles.retryText}>전송 실패 · 다시 보내기</Text>
            </TouchableOpacity>
          )}
          {!tiny && <View style={styles.controls}>
            <View style={styles.paging}>
              <TouchableOpacity
                style={styles.previous}
                disabled={!canGoBack}
                hitSlop={{ top: 12, bottom: 12, left: 8, right: 8 }}
                onPress={() => setSelection({ id: messages[index - 1].id, latestId })}
                accessibilityRole="button"
                accessibilityLabel="이전 대사"
                accessibilityState={{ disabled: !canGoBack }}
              >
                <Icon name="back" size={18} color={canGoBack ? colors.textSecondary : colors.textDisabled} />
              </TouchableOpacity>
              <Text style={styles.pageNumber}>{messages.length ? index + 1 : 0}/{messages.length}</Text>
              <TouchableOpacity
                style={[styles.next, !canGoNext && styles.nextDisabled]}
                disabled={!canGoNext}
                hitSlop={6}
                onPress={() => setSelection({ id: messages[index + 1].id, latestId })}
                accessibilityRole="button"
                accessibilityLabel="다음 대사"
                accessibilityState={{ disabled: !canGoNext }}
              >
                <Icon name="play" size={16} color={colors.white} />
              </TouchableOpacity>
            </View>
          </View>}
        </View>
      </View>
    </View>
  );
};

const styles = StyleSheet.create({
  scene: { flex: 1, minHeight: 0, justifyContent: 'flex-end', overflow: 'hidden' },
  backdrop: { position: 'absolute', top: 0, left: 0, right: 0 },
  portrait: { ...StyleSheet.absoluteFill, width: '100%', height: '100%' },
  dialogueWrap: { marginHorizontal: 12, marginBottom: 6, paddingTop: 18 },
  dialogueWrapCompact: { marginBottom: 4, paddingTop: 16 },
  speaker: {
    position: 'absolute', zIndex: 1, top: 0, flexDirection: 'row', alignItems: 'center', justifyContent: 'center', gap: 8,
    borderRadius: 20, backgroundColor: colors.peachPrimary, paddingHorizontal: 14, paddingVertical: 6,
    minHeight: 34,
    borderWidth: 1.5, borderColor: colors.white,
  },
  aiSpeaker: { left: 14 },
  userSpeaker: { right: 14 },
  speakerName: { color: colors.white, fontSize: 14, lineHeight: 20, fontWeight: '700', maxWidth: 140 },
  speakerVoiceButton: { width: 22, height: 22, alignItems: 'center', justifyContent: 'center' },
  dialogueCard: { backgroundColor: colors.surfaceGlass, borderRadius: 20, borderWidth: 1.5, borderColor: colors.white, paddingHorizontal: 14, paddingTop: 20, paddingBottom: 6 },
  userDialogueCard: { borderWidth: 0, borderColor: 'transparent' },
  dialogueCardCompact: { paddingTop: 18, paddingBottom: 4 },
  dialogueContent: { paddingBottom: 0 },
  dialogueText: { color: colors.textPrimary, fontSize: 15, lineHeight: 23, letterSpacing: -0.3 },
  controls: { flexDirection: 'row', alignItems: 'center', justifyContent: 'space-between', gap: 8, flexWrap: 'wrap', marginTop: 0 },
  paging: { flexDirection: 'row', alignItems: 'center', gap: 3, marginLeft: 'auto' },
  // 투명한 왼쪽 여백만 넓혀 아이콘과 페이지 표시 위치를 유지한다.
  previous: { width: 56, height: 32, paddingLeft: 24, alignItems: 'center', justifyContent: 'center' },
  pageNumber: { fontSize: 10, color: colors.textSecondary, minWidth: 24, textAlign: 'center' },
  next: { width: 32, height: 32, borderRadius: 16, alignItems: 'center', justifyContent: 'center', backgroundColor: colors.peachPrimary },
  nextDisabled: { backgroundColor: colors.peachBorder },
  retry: { flexDirection: 'row', alignItems: 'center', gap: 6, paddingVertical: 6 },
  retryText: { color: colors.error, fontSize: 12 },
});
