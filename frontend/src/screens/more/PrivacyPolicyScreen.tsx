import React, { useRef } from 'react';
import { Linking, ScrollView, StyleSheet, TouchableOpacity, View } from 'react-native';
import { Text } from '../../components/common/AppText';
import { AppHeader } from '../../components/common/AppHeader';
import { privacyPolicy, type PrivacyPolicySection } from '../../content/privacyPolicy';
import { useNavigation } from '../../navigation/NavigationContext';
import { REGISTRATION_TERMS } from '../../services/apiConfig';
import { showNotice } from '../../state/noticeStore';
import { colors } from '../../theme/colors';
import { spacing } from '../../theme/spacing';
import { fontSize, fontWeight } from '../../theme/typography';

export function PrivacyPolicyScreen() {
  const navigation = useNavigation();
  const scroll = useRef<ScrollView>(null);
  const sectionOffsets = useRef<Record<string, number>>({});
  const publishedPolicy = REGISTRATION_TERMS.find(term => term.termsType === 'PRIVACY_POLICY');
  const publishedUrl = publishedPolicy?.url.trim();
  const sections: PrivacyPolicySection[] = privacyPolicy.sections;

  const openLink = async (url: string) => {
    try {
      await Linking.openURL(url);
    } catch {
      showNotice('연결할 수 없습니다. 잠시 후 다시 시도해주세요.', { kind: 'error' });
    }
  };

  return (
    <View style={styles.container}>
      <AppHeader title={privacyPolicy.title} onBack={() => navigation.goBack()} backgroundColor={colors.white} />
      <ScrollView ref={scroll} contentContainerStyle={styles.content}>
        <View style={styles.introduction}>
          <Text style={styles.brand}>{privacyPolicy.operator} · 피치톡</Text>
          <Text style={styles.title} accessibilityRole="header">{privacyPolicy.title}</Text>
          <Text style={styles.metadata}>{privacyPolicy.status}</Text>
          <Text selectable style={styles.paragraph}>{privacyPolicy.introduction}</Text>
        </View>

        {publishedUrl && /^https?:\/\//i.test(publishedUrl) && (
          <TouchableOpacity style={styles.publishedLink} onPress={() => void openLink(publishedUrl)} accessibilityRole="link">
            <Text style={styles.link}>회원가입 동의에 사용하는 게시된 방침 보기</Text>
            {!!publishedPolicy?.version && <Text style={styles.metadata}>버전 {publishedPolicy.version}</Text>}
          </TouchableOpacity>
        )}

        <View style={styles.contents}>
          <Text style={styles.sectionTitle} accessibilityRole="header">목차</Text>
          {privacyPolicy.topics.map((topic, index) => (
            <TouchableOpacity key={topic.id} style={styles.contentsLink} accessibilityRole="button"
              accessibilityLabel={`${topic.title} 항목으로 이동`}
              onPress={() => scroll.current?.scrollTo({ y: Math.max(0, (sectionOffsets.current[topic.id] ?? 0) - spacing.lg), animated: true })}>
              <Text style={styles.contentsNumber}>{index + 1}</Text>
              <Text style={styles.contentsLabel}>{topic.title}</Text>
            </TouchableOpacity>
          ))}
        </View>

        {privacyPolicy.topics.map((topic, index) => (
          <View key={topic.id} style={styles.section}
            onLayout={({ nativeEvent }) => { sectionOffsets.current[topic.id] = nativeEvent.layout.y; }}>
            <Text style={styles.sectionTitle} accessibilityRole="header">{index + 1}. {topic.title}</Text>
            {sections.filter(section => topic.sectionIds.includes(section.id)).map(section => (
              <View key={section.id} style={styles.subsection}>
                <Text style={styles.subsectionTitle} accessibilityRole="header">{section.title}</Text>
                {section.paragraphs.map(paragraph => <Text key={paragraph} selectable style={styles.paragraph}>{paragraph}</Text>)}
                {section.details?.map(detail => (
                  <View key={detail.label} style={styles.detail}>
                    <Text style={styles.detailLabel}>{detail.label}</Text>
                    <Text selectable style={styles.paragraph}>{detail.value}</Text>
                  </View>
                ))}
                {section.items?.map(item => (
                  <View key={item} style={styles.listItem}>
                    <Text style={styles.bullet} accessible={false}>•</Text>
                    <Text selectable style={[styles.paragraph, styles.itemText]}>{item}</Text>
                  </View>
                ))}
                {section.links?.map(link => (
                  <TouchableOpacity key={link.url} style={styles.linkButton} onPress={() => void openLink(link.url)} accessibilityRole="link">
                    <Text style={styles.link}>{link.label}</Text>
                  </TouchableOpacity>
                ))}
              </View>
            ))}
          </View>
        ))}

        <View style={styles.source}>
          <Text style={styles.metadata}>{privacyPolicy.effectiveDate} · {privacyPolicy.changeNotice}</Text>
          <Text style={styles.sourceText}>작성 참고 · 개인정보보호위원회 「개인정보 처리방침 작성지침」 2026. 4.</Text>
          <Text style={styles.sourceText}>생성형 인공지능(AI) 서비스 처리방침 부록 포함</Text>
        </View>
      </ScrollView>
    </View>
  );
}

const styles = StyleSheet.create({
  container: { flex: 1, backgroundColor: colors.white },
  content: { width: '100%', maxWidth: 760, alignSelf: 'center', paddingHorizontal: spacing.xl, paddingBottom: spacing.xxxl },
  introduction: { paddingTop: spacing.lg, paddingBottom: spacing.xl, gap: spacing.sm },
  brand: { color: colors.textSecondary, fontSize: fontSize.sm },
  title: { color: colors.textPrimary, fontSize: fontSize.largeHeading, fontWeight: fontWeight.bold, lineHeight: 34 },
  metadata: { color: colors.textSecondary, fontSize: fontSize.sm, lineHeight: 20 },
  paragraph: { color: colors.textPrimary, fontSize: fontSize.base, lineHeight: 26, flexShrink: 1 },
  publishedLink: { paddingVertical: spacing.lg, gap: spacing.xs },
  contents: { paddingVertical: spacing.xxl, gap: spacing.xs },
  sectionTitle: { color: colors.textPrimary, fontSize: fontSize.title, lineHeight: 28, fontWeight: fontWeight.bold },
  contentsLink: { flexDirection: 'row', alignItems: 'flex-start', minHeight: 44, paddingVertical: spacing.md, gap: spacing.sm },
  contentsNumber: { minWidth: 22, color: colors.textSecondary, fontSize: fontSize.body, lineHeight: 22 },
  contentsLabel: { flex: 1, color: colors.textPrimary, fontSize: fontSize.body, lineHeight: 22 },
  section: { paddingVertical: spacing.xxl, gap: spacing.md, borderTopWidth: StyleSheet.hairlineWidth, borderTopColor: colors.borderLight },
  subsection: { gap: spacing.md, paddingVertical: spacing.sm },
  subsectionTitle: { color: colors.textPrimary, fontSize: fontSize.subtitle, fontWeight: fontWeight.semibold, lineHeight: 26 },
  detail: { gap: spacing.xs, paddingVertical: spacing.sm },
  detailLabel: { color: colors.textPrimary, fontSize: fontSize.base, fontWeight: fontWeight.semibold, lineHeight: 24 },
  listItem: { flexDirection: 'row', alignItems: 'flex-start', gap: spacing.sm },
  bullet: { color: colors.peachPrimary, fontSize: fontSize.base, lineHeight: 26 },
  itemText: { flex: 1 },
  linkButton: { minHeight: 44, justifyContent: 'center', paddingVertical: spacing.sm },
  link: { color: colors.peachHover, fontSize: fontSize.body, fontWeight: fontWeight.semibold, lineHeight: 24, textDecorationLine: 'underline' },
  source: { paddingTop: spacing.xl, gap: spacing.xs },
  sourceText: { color: colors.textSecondary, fontSize: fontSize.xs, lineHeight: 20 },
});
