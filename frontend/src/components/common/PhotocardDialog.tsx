import { Text } from './AppText';
import React from 'react';
import { Modal, StyleSheet, View } from 'react-native';
import type { Photocard } from '../../types/photocard';
import { colors } from '../../theme/colors';
import { spacing } from '../../theme/spacing';
import { fontSize } from '../../theme/typography';
import { photocardGradeColor } from '../../utils/photocardAlbum';
import { PhotocardImage } from './PhotocardImage';
import { PrimaryButton } from './PrimaryButton';

interface PhotocardDialogProps {
  // null이면 보이지 않는다
  card: Photocard | null;
  // 사진 위의 제목. 예) "포토카드를 얻었어요!" (획득 알림), 캐릭터 이름 (사진첩에서 크게 보기)
  title: string;
  onClose: () => void;
  // 넘기면 "사진첩 보기" 버튼을 함께 보여 준다 (채팅 중 획득 알림)
  onOpenAlbum?: () => void;
}

// 포토카드 한 장을 크게 보여 주는 창 (S15P31C109-382)
// 채팅 중 획득 알림과 사진첩의 크게 보기가 같이 쓴다
export const PhotocardDialog: React.FC<PhotocardDialogProps> = ({ card, title, onClose, onOpenAlbum }) => {
  if (!card) return null;
  const gradeColor = photocardGradeColor(card.gradeCode);

  return (
    <Modal visible transparent animationType="fade" onRequestClose={onClose}>
      <View style={styles.overlay}>
        <View style={styles.dialog} accessibilityViewIsModal accessibilityLiveRegion="polite">
          <Text style={styles.title} accessibilityRole="header">{title}</Text>
          <PhotocardImage card={card} style={[styles.image, { borderColor: gradeColor }]} contentFit="contain" />
          <View style={[styles.grade, { backgroundColor: gradeColor }]}>
            <Text style={styles.gradeText}>{card.gradeName}</Text>
          </View>
          <View style={styles.buttons}>
            {onOpenAlbum && (
              <PrimaryButton title="사진첩 보기" variant="secondary" size="sm" onPress={onOpenAlbum}
                style={{ flex: 1, marginRight: spacing.sm }} />
            )}
            <PrimaryButton title="닫기" size="sm" onPress={onClose} style={{ flex: 1 }} />
          </View>
        </View>
      </View>
    </Modal>
  );
};

const styles = StyleSheet.create({
  overlay: {
    flex: 1,
    backgroundColor: 'rgba(16, 36, 64, 0.55)',
    alignItems: 'center',
    justifyContent: 'center',
    padding: spacing.xxl,
  },
  dialog: {
    width: '100%',
    maxWidth: 340,
    backgroundColor: colors.white,
    borderRadius: 20,
    padding: spacing.xl,
    alignItems: 'center',
  },
  title: {
    fontSize: fontSize.title,
    fontWeight: '700',
    color: colors.textPrimary,
    marginBottom: spacing.lg,
    textAlign: 'center',
  },
  image: {
    width: '100%',
    aspectRatio: 3 / 4,
    borderRadius: 14,
    borderWidth: 3,
  },
  grade: {
    marginTop: spacing.md,
    paddingHorizontal: spacing.lg,
    paddingVertical: spacing.xs,
    borderRadius: 999,
  },
  gradeText: {
    color: colors.white,
    fontSize: fontSize.body,
    fontWeight: '700',
  },
  buttons: {
    flexDirection: 'row',
    alignSelf: 'stretch',
    marginTop: spacing.xl,
  },
});
