// 이 페이지는 API 연결 필수 — 현재 backend API가 없어 기존 목업 동작을 유지한다.
import { Text } from '../../components/common/AppText';
import React, { useState } from 'react';
import { ScrollView, StyleSheet, TouchableOpacity, View } from 'react-native';
import { Icon } from '../../components/common/Icon';
import { MOCK_NOTICES } from '../../mocks/notices';
import { useNavigation } from '../../navigation/NavigationContext';
import { colors } from '../../theme/colors';

export const NoticesScreen: React.FC = () => {
  const navigation = useNavigation();
  const [expandedId, setExpandedId] = useState<string | null>(null);

  return (
    <View style={styles.container}>
      <View style={styles.header}>
        <Text style={styles.headerTitle}>공지사항</Text>
        <TouchableOpacity
          style={styles.closeButton}
          onPress={() => navigation.goBack()}
          accessibilityRole="button"
          accessibilityLabel="공지사항 닫기"
        >
          <Icon name="close" size={30} color={colors.textPrimary} />
        </TouchableOpacity>
      </View>

      <ScrollView showsVerticalScrollIndicator={false}>
        {MOCK_NOTICES.map((notice) => {
          const expanded = expandedId === notice.id;
          return (
            <View key={notice.id} style={styles.notice}>
              <TouchableOpacity
                style={styles.noticeToggle}
                onPress={() => setExpandedId(expanded ? null : notice.id)}
                activeOpacity={0.7}
                accessibilityRole="button"
                accessibilityLabel={`${notice.title} ${expanded ? '접기' : '펼치기'}`}
                accessibilityState={{ expanded }}
              >
                <View style={styles.noticeHeading}>
                  <Text style={styles.noticeTitle}>{notice.title}</Text>
                  <Icon
                    name={expanded ? 'chevron-up' : 'chevron-down'}
                    size={24}
                    color={colors.peachPrimary}
                  />
                </View>
                <Text style={styles.noticeDate}>{notice.date}</Text>
              </TouchableOpacity>
              {expanded && (
                <View style={styles.noticeBody}>
                  <Text style={styles.noticeContent}>{notice.content}</Text>
                </View>
              )}
            </View>
          );
        })}
      </ScrollView>
    </View>
  );
};

const styles = StyleSheet.create({
  container: { flex: 1, backgroundColor: colors.membershipBackground },
  header: {
    minHeight: 52,
    flexDirection: 'row',
    alignItems: 'center',
    justifyContent: 'space-between',
    paddingHorizontal: 22,
  },
  headerTitle: { fontSize: 25, fontWeight: '700', color: colors.textPrimary },
  closeButton: { width: 44, height: 44, alignItems: 'center', justifyContent: 'center' },
  notice: { borderBottomWidth: StyleSheet.hairlineWidth, borderBottomColor: colors.borderLight },
  noticeToggle: { paddingHorizontal: 22, paddingVertical: 22 },
  noticeHeading: { flexDirection: 'row', alignItems: 'center', gap: 12 },
  noticeTitle: { flex: 1, fontSize: 18, lineHeight: 26, color: colors.textPrimary },
  noticeDate: { marginTop: 12, fontSize: 14, color: colors.textMuted },
  noticeBody: { backgroundColor: colors.white, paddingHorizontal: 22, paddingVertical: 26 },
  noticeContent: { fontSize: 16, lineHeight: 26, color: colors.textPrimary },
});

export default NoticesScreen;
