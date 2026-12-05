import { Text } from './AppText';
import React, { useEffect, useState } from 'react';
import {
  View,
  TextInput,
  StyleSheet,
  TouchableOpacity,
  Platform,
} from 'react-native';
import { colors } from '../../theme/colors';
import { spacing } from '../../theme/spacing';
import { fontSize } from '../../theme/typography';
import { Icon } from './Icon';

// Keep unfinished drafts per room for this app session; do not write conversations to storage.
const roomDrafts = new Map<string, string>();

interface ChatInputProps {
  draftKey?: string;
  onComposerActivity?: () => void;
  onSend: (text: string) => boolean | void;
  isLoading?: boolean;
  disabled?: boolean;
  sendDisabled?: boolean;
  onSendBlocked?: () => void;
  remainingQuota?: number; // 오늘 남은 대화 횟수 (S15P31C109-292)
  placeholder?: string;
  // 보낸 글을 입력창에 되돌린다 (예: 한도 초과로 서버에 저장되지 않음). id가 바뀔 때마다 한 번 적용한다
  // 그사이 새로 쓴 글이 있으면 지우지 않고 되돌린 글 뒤에 붙인다
  restoreDraft?: { id: number; text: string };
  // 입력을 잠그고 입력창 자리에 안내를 보여 준다 (예: 오늘 대화 횟수 소진, S15P31C109-292)
  // 쓰던 글은 지우지 않고 남겨 두었다가 잠금이 풀리면 다시 보여 준다
  lockedNotice?: { message: string; actionTitle?: string; onAction?: () => void };
  enterToSend?: boolean;
  textScale?: number;
}

export const ChatInput: React.FC<ChatInputProps> = ({
  onSend,
  draftKey,
  onComposerActivity,
  isLoading = false,
  disabled = false,
  sendDisabled = false,
  onSendBlocked,
  remainingQuota,
  placeholder,
  restoreDraft,
  lockedNotice,
  enterToSend = false,
  textScale = 1,
}) => {
  const [text, setText] = useState(draftKey ? roomDrafts.get(draftKey) || '' : '');
  const updateDraft = (value: string) => {
    setText(value);
    onComposerActivity?.();
    if (draftKey) {
      if (value) roomDrafts.set(draftKey, value);
      else roomDrafts.delete(draftKey);
    }
  };

  useEffect(() => {
    if (!restoreDraft?.text) return;
    setText((current) => {
      const restored = (current.trim() ? `${restoreDraft.text}\n${current}` : restoreDraft.text).slice(0, 500);
      if (draftKey) roomDrafts.set(draftKey, restored);
      return restored;
    });
  }, [restoreDraft?.id]);

  const handleSend = () => {
    if (disabled || sendDisabled) return;
    if (isLoading) { onSendBlocked?.(); return; }
    if (!text.trim()) return;
    const toSend = text.trim();
    // 동기 승인 결과를 보고 지운다. 렌더 전 연속 클릭도 초안을 잃지 않는다.
    if (onSend(toSend) !== false) updateDraft('');
  };

  const dynamicPlaceholder = placeholder || '메시지를 입력하세요…';

  const canSend = text.trim().length > 0 && !isLoading && !disabled && !sendDisabled;

  if (lockedNotice) {
    return (
      <View style={styles.container}>
        <View style={[styles.capsule, styles.lockedCapsule]} accessibilityRole="alert">
          <Icon name="clock" size={18} color={colors.textMuted} />
          <Text style={styles.lockedText} numberOfLines={2}>{lockedNotice.message}</Text>
          {lockedNotice.actionTitle && lockedNotice.onAction && (
            <TouchableOpacity style={styles.lockedAction} onPress={lockedNotice.onAction} hitSlop={5}
              accessibilityRole="button" accessibilityLabel={lockedNotice.actionTitle}>
              <Text style={styles.lockedActionText}>{lockedNotice.actionTitle}</Text>
            </TouchableOpacity>
          )}
        </View>
      </View>
    );
  }

  return (
    <View style={styles.container}>
      {remainingQuota !== undefined && <View style={styles.quotaRow}>
        <Icon name="heart" size={17} color={colors.peachPrimary} />
        <Text style={styles.quotaText}>메시지 {remainingQuota}회 남음</Text>
      </View>}
      {text.length >= 400 && <Text style={[styles.characterCount, text.length >= 500 && styles.characterLimit]}
        accessibilityLabel={`메시지 ${text.length}자, 최대 500자`}>
        {text.length}/500{text.length >= 500 ? ' · 최대 길이에 도달했어요' : ''}
      </Text>}
      <View style={styles.capsule}>
        <TextInput
          style={[styles.input, { fontSize: styles.input.fontSize * textScale, lineHeight: styles.input.lineHeight * textScale }]}
          placeholder={dynamicPlaceholder}
          placeholderTextColor={colors.textMuted}
          value={text}
          onChangeText={updateDraft}
          onFocus={onComposerActivity}
          onContentSizeChange={onComposerActivity}
          multiline
          maxLength={500}
          editable={!disabled}
          returnKeyType={enterToSend ? 'send' : 'default'}
          submitBehavior={enterToSend ? 'submit' : 'newline'}
          onSubmitEditing={enterToSend ? handleSend : undefined}
          accessibilityLabel="메시지 입력창"
        />

        <TouchableOpacity
          style={[styles.sendButton, canSend && styles.sendButtonActive]}
          onPress={handleSend}
          disabled={disabled || sendDisabled || (!isLoading && !text.trim())}
          activeOpacity={0.7}
          hitSlop={5}
          accessibilityLabel="메시지 전송"
          accessibilityRole="button"
          accessibilityState={{ disabled: disabled || sendDisabled || (!isLoading && !text.trim()), busy: isLoading || sendDisabled }}
        >
          <Icon
            name="send"
            size={18}
            color={colors.white}
          />
        </TouchableOpacity>
      </View>
    </View>
  );
};

const styles = StyleSheet.create({
  container: {
    paddingHorizontal: spacing.lg,
    paddingVertical: 6,
    backgroundColor: colors.backgroundSecondary,
  },
  characterCount: { textAlign: 'right', color: colors.textSecondary, fontSize: fontSize.xs, marginBottom: 4, paddingHorizontal: spacing.sm },
  characterLimit: { color: colors.peachHover },
  quotaRow: { flexDirection: 'row', alignItems: 'center', gap: 7, paddingHorizontal: spacing.sm, marginBottom: 8 },
  quotaText: { color: colors.textSecondary, fontSize: fontSize.xs },
  capsule: {
    flexDirection: 'row',
    alignItems: 'center',
    backgroundColor: colors.surfaceGlass,
    borderWidth: 1,
    borderColor: colors.white,
    borderRadius: 24,
    paddingHorizontal: spacing.md,
    paddingVertical: Platform.OS === 'ios' ? 2 : 0,
    minHeight: 44,
  },
  input: {
    flex: 1,
    fontSize: fontSize.body,
    lineHeight: 20,
    color: colors.textPrimary,
    paddingVertical: 6,
    minHeight: 34,
    maxHeight: 80,
  },
  sendButton: {
    width: 34,
    height: 34,
    borderRadius: 17,
    backgroundColor: colors.peachBorder,
    justifyContent: 'center',
    alignItems: 'center',
    marginLeft: spacing.xs,
  },
  sendButtonActive: {
    backgroundColor: colors.peachPrimary,
  },
  lockedCapsule: {
    backgroundColor: colors.white,
    paddingLeft: spacing.md,
    paddingRight: 6,
    paddingVertical: 6,
    gap: spacing.sm,
  },
  lockedText: {
    flex: 1,
    color: colors.textMuted,
    fontSize: fontSize.body,
  },
  lockedAction: {
    backgroundColor: colors.peachLight,
    borderRadius: 18,
    paddingHorizontal: 14,
    minHeight: 34,
    justifyContent: 'center',
  },
  lockedActionText: {
    color: colors.peachHover,
    fontSize: fontSize.sm,
    fontWeight: '700',
  },
});

export default ChatInput;
