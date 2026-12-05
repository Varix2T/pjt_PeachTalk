import { Text } from '../../components/common/AppText';
import React from 'react';
import { ScrollView, StyleSheet, TouchableOpacity, View } from 'react-native';
import { Avatar } from '../../components/common/Avatar';
import { Icon, IconName } from '../../components/common/Icon';
import { useNavigation } from '../../navigation/NavigationContext';
import { useApp } from '../../state/AppContext';
import { colors } from '../../theme/colors';
import { spacing } from '../../theme/spacing';
import { fontSize } from '../../theme/typography';

interface MenuItem {
  title: string;
  icon: IconName;
  onPress: () => void;
}

export const MoreScreen: React.FC = () => {
  const { user } = useApp();
  const navigation = useNavigation();

  const menuItems: MenuItem[] = [
    { title: '마이페이지', icon: 'user', onPress: () => navigation.navigate('ProfileEdit') },
    { title: '포토카드 사진첩', icon: 'image', onPress: () => navigation.navigate('PhotocardAlbum') },
    { title: '구독 관리', icon: 'credit-card', onPress: () => navigation.navigate('Subscription') },
    { title: '공지사항', icon: 'bell', onPress: () => navigation.navigate('Notices') },
    { title: '자주 묻는 질문', icon: 'help', onPress: () => navigation.navigate('CustomerSupport') },
  ];

  return (
    <View style={styles.container}>
      <ScrollView contentContainerStyle={styles.content} showsVerticalScrollIndicator={false}>
        <View style={styles.hero}>
          <View style={styles.header}>
            <TouchableOpacity
              style={styles.settingsButton}
              onPress={() => navigation.navigate('Settings')}
              accessibilityRole="button"
              accessibilityLabel="환경 설정"
            >
              <Icon name="settings" size={25} color={colors.textMuted} />
            </TouchableOpacity>
          </View>

          <TouchableOpacity
            style={styles.profile}
            onPress={() => navigation.navigate('ProfileEdit')}
            activeOpacity={0.8}
            accessibilityRole="button"
            accessibilityLabel="마이페이지 열기"
          >
            <Avatar
              size={128}
              isUserPlaceholder
              imageUrl={user.avatarImageUri}
              backgroundColor={user.avatarPlaceholderColor || colors.avatarPlaceholder}
            />
            <Text style={styles.userName}>{user.name}</Text>
            <Text style={styles.userEmail}>{user.email}</Text>
          </TouchableOpacity>
        </View>

        <View style={styles.menu}>
          {menuItems.map((item) => (
            <TouchableOpacity
              key={item.title}
              style={styles.menuRow}
              onPress={item.onPress}
              activeOpacity={0.7}
              accessibilityRole="button"
              accessibilityLabel={item.title}
            >
              <Icon name={item.icon} size={27} color={colors.textMuted} />
              <Text style={styles.menuTitle}>{item.title}</Text>
              <Icon name="chevron-right" size={24} color={colors.peachPrimary} />
            </TouchableOpacity>
          ))}
        </View>
      </ScrollView>
    </View>
  );
};

const styles = StyleSheet.create({
  container: {
    flex: 1,
    backgroundColor: colors.white,
  },
  content: {
    flexGrow: 1,
    backgroundColor: colors.white,
  },
  hero: {
    backgroundColor: colors.background,
    paddingHorizontal: 22,
    paddingTop: 4,
    paddingBottom: 38,
  },
  header: {
    minHeight: 64,
    flexDirection: 'row',
    alignItems: 'center',
    justifyContent: 'flex-end',
  },
  settingsButton: {
    width: 44,
    height: 44,
    alignItems: 'center',
    justifyContent: 'center',
  },
  profile: {
    alignItems: 'center',
    paddingTop: 28,
  },
  userName: {
    color: colors.textPrimary,
    fontSize: fontSize.title,
    fontWeight: '700',
    marginTop: 18,
  },
  userEmail: {
    color: colors.textSecondary,
    fontSize: 16,
    marginTop: 6,
  },
  menu: {
    marginHorizontal: 22,
    paddingVertical: spacing.sm,
    gap: spacing.sm,
  },
  menuRow: {
    minHeight: 70,
    flexDirection: 'row',
    alignItems: 'center',
    gap: 22,
    paddingHorizontal: 6,
  },
  menuTitle: {
    flex: 1,
    fontSize: 18,
    color: colors.textPrimary,
  },
});

export default MoreScreen;
