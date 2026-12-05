import { Text } from '../../components/common/AppText';
import React, { useCallback, useMemo, useRef, useState } from 'react';
import { ScrollView, StyleSheet, TouchableOpacity, View } from 'react-native';
import { useFocusEffect } from '@react-navigation/native';
import { EmptyState, ErrorState, LoadingState } from '../../components/common/FeedbackStates';
import { Icon } from '../../components/common/Icon';
import { PhotocardDialog } from '../../components/common/PhotocardDialog';
import { PhotocardImage } from '../../components/common/PhotocardImage';
import { useNavigation } from '../../navigation/NavigationContext';
import { ApiError } from '../../services/apiClient';
import { photocardService } from '../../services/photocardService';
import { useApp } from '../../state/AppContext';
import { colors } from '../../theme/colors';
import { spacing } from '../../theme/spacing';
import { fontSize } from '../../theme/typography';
import type { Photocard } from '../../types/photocard';
import { groupPhotocards, photocardGradeColor } from '../../utils/photocardAlbum';

// 사용자 사진첩 (S15P31C109-382). 더보기 → 포토카드 사진첩
// 한 캐릭터와 대화를 50번 할 때마다 서버가 포토카드 한 장을 준다. 여기서는 얻은 카드를 캐릭터별로 모아 보여 준다
// 화면에 들어올 때마다 다시 불러온다 (채팅 중에 새 카드를 얻고 돌아왔을 때 바로 보이게)
export const PhotocardAlbumScreen: React.FC = () => {
  const navigation = useNavigation();
  const { characters } = useApp();
  const [cards, setCards] = useState<Photocard[] | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [selected, setSelected] = useState<Photocard | null>(null);
  const request = useRef(0);

  const load = useCallback(async () => {
    const requestId = ++request.current;
    setError(null);
    try {
      const result = await photocardService.getMyPhotocards();
      if (requestId === request.current) setCards(result);
    } catch (failure) {
      if (requestId !== request.current) return;
      setError(failure instanceof ApiError ? failure.message : '사진첩을 불러오지 못했어요. 잠시 후 다시 시도해 주세요.');
    }
  }, []);

  useFocusEffect(useCallback(() => {
    void load();
    return () => { request.current++; }; // 화면을 떠난 뒤 도착한 응답은 버린다
  }, [load]));

  const groups = useMemo(() => groupPhotocards(cards ?? [], characters), [cards, characters]);
  const selectedName = selected
    ? characters.find((character) => character.id === selected.characterId)?.name ?? '포토카드'
    : '';

  return (
    <View style={styles.container}>
      <View style={styles.header}>
        <Text style={styles.headerTitle}>포토카드 사진첩</Text>
        <TouchableOpacity
          style={styles.closeButton}
          onPress={() => navigation.goBack()}
          accessibilityRole="button"
          accessibilityLabel="사진첩 닫기"
        >
          <Icon name="close" size={30} color={colors.textPrimary} />
        </TouchableOpacity>
      </View>

      {error && !cards ? (
        <ErrorState message={error} onRetry={() => void load()} />
      ) : !cards ? (
        <LoadingState message="사진첩을 불러오는 중…" />
      ) : cards.length === 0 ? (
        <EmptyState
          icon="image"
          title="아직 얻은 포토카드가 없어요"
          description="한 캐릭터와 대화를 50번 나눌 때마다 포토카드를 한 장 받을 수 있어요."
        />
      ) : (
        <ScrollView contentContainerStyle={styles.content} showsVerticalScrollIndicator={false}>
          <Text style={styles.guide}>한 캐릭터와 대화를 50번 나눌 때마다 포토카드를 한 장 받아요.</Text>
          {groups.map((group) => (
            <View key={group.characterId} style={styles.group}>
              <Text style={styles.groupTitle} accessibilityRole="header">
                {group.characterName} <Text style={styles.groupCount}>{group.cards.length}장</Text>
              </Text>
              <View style={styles.grid}>
                {group.cards.map((card) => (
                  <TouchableOpacity
                    key={card.id}
                    style={styles.cell}
                    onPress={() => setSelected(card)}
                    activeOpacity={0.8}
                    accessibilityRole="button"
                    accessibilityLabel={`${group.characterName} ${card.gradeName} 포토카드 크게 보기`}
                  >
                    <PhotocardImage card={card} style={[styles.card, { borderColor: photocardGradeColor(card.gradeCode) }]} />
                    <View style={[styles.grade, { backgroundColor: photocardGradeColor(card.gradeCode) }]}>
                      <Text style={styles.gradeText}>{card.gradeName}</Text>
                    </View>
                  </TouchableOpacity>
                ))}
              </View>
            </View>
          ))}
        </ScrollView>
      )}

      <PhotocardDialog card={selected} title={selectedName} onClose={() => setSelected(null)} />
    </View>
  );
};

const styles = StyleSheet.create({
  container: { flex: 1, backgroundColor: colors.background },
  header: {
    minHeight: 52,
    flexDirection: 'row',
    alignItems: 'center',
    justifyContent: 'space-between',
    paddingHorizontal: 22,
  },
  headerTitle: { fontSize: 25, fontWeight: '700', color: colors.textPrimary },
  closeButton: { width: 44, height: 44, alignItems: 'center', justifyContent: 'center' },
  content: { paddingHorizontal: 22, paddingBottom: spacing.huge },
  guide: { fontSize: fontSize.body, color: colors.textSecondary, marginTop: spacing.sm },
  group: { marginTop: spacing.xxl },
  groupTitle: { fontSize: fontSize.title, fontWeight: '700', color: colors.textPrimary, marginBottom: spacing.md },
  groupCount: { fontSize: fontSize.body, fontWeight: '400', color: colors.textMuted },
  // 한 줄에 3장. 칸 너비를 %로 잡고 사이 여백은 칸 안쪽 여백으로 준다
  grid: { flexDirection: 'row', flexWrap: 'wrap', marginHorizontal: -spacing.xs },
  cell: { width: '33.333%', padding: spacing.xs },
  card: { width: '100%', aspectRatio: 3 / 4, borderRadius: 10, borderWidth: 2 },
  grade: {
    position: 'absolute',
    left: spacing.sm + spacing.xs,
    top: spacing.sm + spacing.xs,
    paddingHorizontal: spacing.sm,
    paddingVertical: 2,
    borderRadius: 999,
  },
  gradeText: { color: colors.white, fontSize: 11, fontWeight: '700' },
});

export default PhotocardAlbumScreen;
