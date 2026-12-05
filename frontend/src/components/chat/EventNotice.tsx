import React from 'react';
import { Linking, StyleSheet, TouchableOpacity, View } from 'react-native';
import { Text } from '../common/AppText';
import { Icon } from '../common/Icon';
import type { ChatMessageEvent } from '../../types/chat';
import { colors } from '../../theme/colors';
import { spacing } from '../../theme/spacing';
import { fontSize, fontWeight } from '../../theme/typography';

// 캐릭터 이벤트 공지 표시 (S15P31C109-419)
// 관리자가 등록한 공지(음원·뮤직비디오 발매 등)가 캐릭터의 대화와 구분되도록 말풍선 위에 붙인다
export const EVENT_NOTICE_LABEL = '이벤트 공지';

export const EventNoticeBadge: React.FC<{ tone?: 'light' | 'dark' }> = ({ tone = 'light' }) => (
  <View style={[styles.badge, tone === 'dark' && styles.badgeDark]} accessibilityRole="text" accessibilityLabel={EVENT_NOTICE_LABEL}>
    <Icon name="bell" size={11} color={tone === 'dark' ? colors.white : colors.peachPrimary} />
    <Text style={[styles.badgeText, tone === 'dark' && styles.badgeTextDark]}>{EVENT_NOTICE_LABEL}</Text>
  </View>
);

// 공지의 링크 버튼. 주소는 응답을 읽을 때 https://만 남겼다 (chatApi parseEvent)
// 열 수 없는 주소면 조용히 넘어간다 (대화 화면에 오류를 띄우지 않는다)
export const openEventLink = (url: string) => {
  Linking.openURL(url).catch(() => undefined);
};

export const EventLinkButton: React.FC<{ event: ChatMessageEvent }> = ({ event }) => {
  if (!event.link) return null;
  const { url, label } = event.link;
  return (
    <TouchableOpacity
      style={styles.linkButton}
      onPress={() => openEventLink(url)}
      activeOpacity={0.7}
      accessibilityRole="link"
      accessibilityLabel={`${label} 열기`}
    >
      <Icon name="link" size={13} color={colors.peachPrimary} />
      <Text style={styles.linkText} numberOfLines={1}>{label}</Text>
    </TouchableOpacity>
  );
};

const styles = StyleSheet.create({
  badge: {
    flexDirection: 'row',
    alignItems: 'center',
    alignSelf: 'flex-start',
    // 바탕·테두리 없이 아이콘과 글씨만 보인다
    paddingVertical: 2,
    marginBottom: spacing.xs,
  },
  badgeDark: {
    marginBottom: 0,
    marginLeft: spacing.xs,
  },
  badgeText: {
    marginLeft: 3,
    fontSize: fontSize.xs,
    fontWeight: fontWeight.semibold,
    color: colors.peachPrimary,
  },
  badgeTextDark: {
    color: colors.white,
  },
  linkButton: {
    flexDirection: 'row',
    alignItems: 'center',
    alignSelf: 'flex-start',
    marginTop: spacing.xs + 2,
    paddingHorizontal: spacing.md,
    paddingVertical: 7,
    minHeight: 36,
    borderRadius: 18,
    // 테두리 없이 연분홍 바탕으로 구분한다 (말풍선 안의 흰 바탕 위에서도 버튼으로 보이게)
    backgroundColor: colors.peachLight,
  },
  linkText: {
    marginLeft: 4,
    fontSize: fontSize.sm,
    fontWeight: fontWeight.semibold,
    color: colors.peachPrimary,
    flexShrink: 1,
  },
});
