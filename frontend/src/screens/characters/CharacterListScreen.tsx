import { Text } from '../../components/common/AppText';
import React, { useCallback, useRef } from 'react';
import {
  AppState,
  View,
  StyleSheet,
  ScrollView,
  TouchableOpacity,
} from 'react-native';
import { useFocusEffect } from '@react-navigation/native';
import { useApp } from '../../state/AppContext';
import { useNavigation } from '../../navigation/NavigationContext';
import { colors } from '../../theme/colors';
import { spacing } from '../../theme/spacing';
import { fontSize, fontWeight } from '../../theme/typography';
import { AppHeader } from '../../components/common/AppHeader';
import { Avatar } from '../../components/common/Avatar';
import { CharacterRow } from '../../components/common/CharacterRow';
import { Icon } from '../../components/common/Icon';

export const CharacterListScreen: React.FC = () => {
  const { user, characters, refreshCharactersSilently } = useApp();
  const navigation = useNavigation();

  // 이 화면에 돌아올 때와 앱이 다시 앞으로 올 때 캐릭터 목록을 조용히 다시 받는다 (S15P31C109-360)
  // 관리자가 바꾼 대표 사진·배경이 다시 로그인하지 않아도 목록·아바타·프로필 화면에 반영되게 한다
  // 함수는 그릴 때마다 새로 만들어지므로 ref로 최신 함수를 부른다 (그래야 화면에 들어올 때 한 번만 등록된다)
  const refreshRef = useRef(refreshCharactersSilently);
  refreshRef.current = refreshCharactersSilently;
  useFocusEffect(useCallback(() => {
    refreshRef.current();
    const subscription = AppState.addEventListener('change', (state) => {
      if (state === 'active') refreshRef.current();
    });
    return () => subscription.remove();
  }, []));

  return (
    <View style={styles.container}>
      <AppHeader title="목록" style={styles.header} />

      <ScrollView
        style={styles.scrollView}
        contentContainerStyle={styles.scrollContent}
        showsVerticalScrollIndicator={false}
      >
        {/* 사용자 프로필 요약 카드 (참고 이미지 상단) */}
        <TouchableOpacity
          style={styles.userProfileCard}
          onPress={() => navigation.navigate('ProfileEdit')}
          activeOpacity={0.7}
          accessibilityLabel="마이페이지 열기"
        >
          <Avatar
            size={64}
            name={user.name}
            isUserPlaceholder
            imageUrl={user.avatarImageUri}
            backgroundColor={user.avatarPlaceholderColor || colors.avatarPlaceholder}
          />
          <View style={styles.userInfo}>
            <Text style={styles.userName}>{user.name}</Text>
            {!!user.statusMessage?.trim() && (
              <Text style={styles.userStatus} numberOfLines={1}>
                {user.statusMessage}
              </Text>
            )}
          </View>
          <Icon name="chevron-right" size={18} color={colors.textMuted} />
        </TouchableOpacity>

        {/* 아티스트 목록 */}
        <View style={styles.sectionHeader}>
          <View style={styles.sectionTitleRow}>
            <Text style={styles.sectionTitle}>아티스트</Text>
            <Text style={styles.sectionCount}>{characters.length}</Text>
          </View>
        </View>

        {/* 캐릭터 3명 고정 목록 (아야, 코미, 니아) */}
        <View style={styles.characterList}>
          {characters.map((char) => (
            <CharacterRow
              key={char.id}
              character={char}
              onPress={() =>
                navigation.navigate('CharacterProfile', {
                  characterId: char.id,
                })
              }
            />
          ))}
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
  scrollContent: {
    paddingBottom: spacing.xxl,
  },
  userProfileCard: {
    flexDirection: 'row',
    alignItems: 'center',
    paddingHorizontal: spacing.lg,
    paddingVertical: spacing.xl,
    borderBottomWidth: StyleSheet.hairlineWidth,
    borderBottomColor: colors.borderLight,
    backgroundColor: colors.background,
  },
  userInfo: {
    flex: 1,
    marginLeft: spacing.md,
    justifyContent: 'center',
  },
  userName: {
    fontSize: fontSize.title,
    fontWeight: fontWeight.bold,
    color: colors.textPrimary,
  },
  userStatus: {
    fontSize: fontSize.sm,
    color: colors.textSecondary,
    marginTop: 6,
  },
  sectionHeader: {
    flexDirection: 'row',
    justifyContent: 'space-between',
    alignItems: 'center',
    paddingHorizontal: spacing.lg,
    paddingTop: spacing.xxl,
    paddingBottom: spacing.xs,
  },
  sectionTitleRow: {
    flexDirection: 'row',
    alignItems: 'center',
  },
  sectionTitle: {
    fontSize: fontSize.title,
    fontWeight: fontWeight.bold,
    color: colors.textPrimary,
  },
  sectionCount: {
    fontSize: fontSize.xs,
    color: colors.peachPrimary,
    fontWeight: fontWeight.bold,
    marginLeft: 6,
  },
  characterList: {
    marginTop: spacing.xs,
  },
});

export default CharacterListScreen;
