import { Text } from '../../components/common/AppText';
import React, { useCallback, useEffect, useState } from 'react';
import {
  View,
  StyleSheet,
  ScrollView,
  Image,
  Pressable,
  useWindowDimensions,
  type ImageSourcePropType,
} from 'react-native';
import { useFocusEffect } from '@react-navigation/native';
import type { PlanTier, SubscriptionPlan } from '../../types/subscription';
import { useApp } from '../../state/AppContext';
import { useNavigation } from '../../navigation/NavigationContext';
import { subscriptionService } from '../../services/subscriptionService';
import { clearPaymentPending, hasPendingPayment } from '../../services/paymentPending';
import { colors } from '../../theme/colors';
import { spacing } from '../../theme/spacing';
import { fontSize, fontWeight } from '../../theme/typography';
import { AppHeader } from '../../components/common/AppHeader';
import { PrimaryButton } from '../../components/common/PrimaryButton';
import { showNotice } from '../../state/noticeStore';

// 투명 여백을 제외한 그림 높이로 배율을 맞춘다.
const planImages: Record<PlanTier, { source: ImageSourcePropType; width: number; visibleHeight: number }> = {
  FREE: { source: require('../../../assets/subscription/fruit-single.png'), width: 571, visibleHeight: 576 },
  PRO: { source: require('../../../assets/subscription/fruit-pair.png'), width: 1167, visibleHeight: 609 },
  MAX: { source: require('../../../assets/subscription/fruit-trio.png'), width: 1920, visibleHeight: 609 },
};

// 구독 멤버십: 플랜 목록. 유료 플랜을 고르면 결제 수단 선택 화면(SubscriptionCheckout)으로 이동한다 (S15P31C109-289)
// 내 구독 정보와 해지 버튼은 결제 내역 화면 상단에 있다. Free 플랜 선택으로 해지하지 않는다 (S15P31C109-290)
export const SubscriptionScreen: React.FC = () => {
  const navigation = useNavigation();
  const { currentPlan, setCurrentPlan } = useApp();
  const { width, fontScale } = useWindowDimensions();
  const compact = width < 360 || fontScale > 1.2;
  const peachHeight = (compact ? 96 : 120) * planImages.MAX.visibleHeight / planImages.MAX.width;
  const ticketSplit = (compact ? 96 : 120) + spacing.md + spacing.xs;
  const [plans, setPlans] = useState<SubscriptionPlan[]>([]);
  const [loadError, setLoadError] = useState<string | null>(null);
  const [isPaymentPending, setIsPaymentPending] = useState(hasPendingPayment);
  const [isRefreshing, setIsRefreshing] = useState(false);

  // 현재 플랜을 다시 불러온다. 유료 플랜이 확인되면 "결제 확인 중" 안내를 지운다
  const refreshSubscription = async () => {
    const current = await subscriptionService.getMySubscription();
    setCurrentPlan(current.planCode);
    if (current.planCode !== 'FREE') clearPaymentPending();
    setIsPaymentPending(hasPendingPayment());
  };

  useEffect(() => {
    subscriptionService.getPlans()
      .then(setPlans)
      .catch((failure) => setLoadError(failure instanceof Error ? failure.message : '구독 정보를 불러오지 못했습니다.'));
  }, []);

  // 처음 들어올 때와 결제 수단 선택 화면에서 돌아올 때마다 현재 플랜을 다시 불러온다
  useFocusEffect(useCallback(() => {
    refreshSubscription().catch((failure) => setLoadError(failure instanceof Error ? failure.message : '구독 정보를 불러오지 못했습니다.'));
  }, []));

  const handleCheckStatus = async () => {
    if (isRefreshing) return;
    setIsRefreshing(true);
    try {
      await refreshSubscription();
      showNotice(hasPendingPayment() ? '아직 결제 결과가 반영되지 않았어요. 잠시 후 다시 확인해 주세요.' : '구독 상태를 확인했어요.');
    } catch (failure) {
      showNotice(failure instanceof Error ? failure.message : '구독 정보를 불러오지 못했습니다.', { kind: 'error' });
    } finally {
      setIsRefreshing(false);
    }
  };

  const handleSelectPlan = (plan: SubscriptionPlan) => {
    if (plan.id === currentPlan) {
      showNotice('현재 이용 중인 멤버십 플랜입니다.');
      return;
    }
    if (plan.id === 'FREE') return; // Free 카드에는 버튼이 없다. 해지는 결제 내역 화면의 해지 버튼으로
    navigation.navigate('SubscriptionCheckout', { planCode: plan.id });
  };

  return (
    <View style={styles.container}>
      <AppHeader title="구독 멤버십" onBack={() => navigation.goBack()}
        backgroundColor={colors.membershipBackground} textColor={colors.textPrimary} />

      <ScrollView
        style={styles.scrollView}
        contentContainerStyle={styles.scrollContent}
        showsVerticalScrollIndicator={false}
      >
        <View style={styles.introBox}>
          <Text style={styles.introTitle}>아티스트와 가깝게</Text>
          <Text style={styles.introSubtitle}>
            원하는 멤버십을 선택하여 아티스트와의 특별한 대화 및 음성 혜택을 누려보세요.
          </Text>
        </View>

        {loadError && <Text style={styles.loadError} accessibilityRole="alert">{loadError}</Text>}
        {isPaymentPending && (
          <View style={styles.pendingBox} accessibilityRole="alert">
            <Text style={styles.pendingTitle}>결제 결과를 확인하고 있어요</Text>
            <Text style={styles.pendingText}>
              결제가 승인됐다면 최대 1시간 안에 구독에 자동으로 반영돼요. 중복 결제를 막기 위해 다시 결제하기 전에 상태를 먼저 확인해 주세요.
            </Text>
            <PrimaryButton title="구독 상태 다시 확인" variant="secondary" size="sm" isLoading={isRefreshing}
              onPress={handleCheckStatus} style={styles.pendingButton} />
          </View>
        )}

        {plans.map((plan) => {
          const isCurrent = plan.id === currentPlan;
          const image = planImages[plan.id];

          return (
            <Pressable
              key={plan.id}
              style={[styles.planCard, isCurrent && styles.currentPlanCard]}
              onPress={() => handleSelectPlan(plan)}
              disabled={isCurrent || plan.id === 'FREE'}
              accessibilityRole="button"
              accessibilityLabel={`${plan.name} ${plan.id === 'FREE' ? '무료' : plan.priceText}`}
              accessibilityState={{ selected: isCurrent, disabled: isCurrent || plan.id === 'FREE' }}
            >
              <View style={StyleSheet.absoluteFill} pointerEvents="none"
                accessibilityElementsHidden importantForAccessibility="no-hide-descendants">
                <View style={[styles.ticketDivider, { left: ticketSplit }]} />
                <View style={[styles.ticketCutout, styles.ticketCutoutTop, { left: ticketSplit - 8 }]} />
                <View style={[styles.ticketCutout, styles.ticketCutoutBottom, { left: ticketSplit - 8 }]} />
              </View>
              {isCurrent && (
                <View style={styles.currentPill}>
                  <Text style={styles.currentPillText}>이용 중</Text>
                </View>
              )}
              <View style={styles.planRow}>
                <View style={[styles.planImageFrame, compact && styles.planImageFrameCompact]}>
                  <Image source={image.source} resizeMode="contain"
                    style={{ width: peachHeight * image.width / image.visibleHeight, height: '100%' }} accessible={false} />
                </View>
                <View style={styles.planInfo}>
                  <View style={styles.planDescription}>
                    <View style={styles.planTitleRow}>
                      <Text style={styles.planName}>{plan.name}</Text>
                      {plan.badge && (
                        <View style={styles.badgePill}>
                          <Text style={styles.badgeText}>{plan.badge}</Text>
                        </View>
                      )}
                    </View>
                    <View style={styles.benefitsList}>
                      {plan.benefits.map((benefit, bIdx) => (
                        <Text key={bIdx} style={styles.benefitText} numberOfLines={1} adjustsFontSizeToFit>{benefit}</Text>
                      ))}
                    </View>
                  </View>
                  <View style={styles.priceAction}>
                    <Text style={styles.priceText}>{plan.id === 'FREE' ? '무료' : plan.priceText}</Text>
                  </View>
                </View>
              </View>
            </Pressable>
          );
        })}
        {currentPlan !== 'FREE' && (
          <Text style={styles.freeHint}>
            구독 해지는 설정 &gt; 결제 내역에서 할 수 있어요.
            {'\n'}해지하면 이용 기간이 끝난 뒤 Free 플랜으로 바뀌어요.
          </Text>
        )}
      </ScrollView>
    </View>
  );
};

const styles = StyleSheet.create({
  container: {
    flex: 1,
    backgroundColor: colors.membershipBackground,
  },
  scrollView: {
    flex: 1,
  },
  scrollContent: {
    padding: spacing.lg,
    paddingTop: spacing.sm,
    paddingBottom: spacing.xxl,
  },
  introBox: {
    marginBottom: spacing.md,
  },
  introTitle: {
    fontSize: fontSize.heading,
    fontWeight: fontWeight.bold,
    color: colors.textPrimary,
  },
  introSubtitle: {
    fontSize: fontSize.sm,
    color: colors.charcoalCard,
    marginTop: 4,
  },
  loadError: { color: colors.textPrimary, fontSize: fontSize.sm, marginBottom: spacing.sm },
  pendingBox: {
    backgroundColor: '#842C55',
    borderRadius: 14,
    padding: spacing.md,
    marginBottom: spacing.lg,
  },
  pendingTitle: {
    fontSize: fontSize.base,
    fontWeight: fontWeight.bold,
    color: colors.white,
  },
  pendingText: {
    fontSize: fontSize.sm,
    color: colors.peachLight,
    marginTop: 4,
    lineHeight: 19,
  },
  pendingButton: {
    marginTop: spacing.sm,
  },
  planCard: {
    paddingHorizontal: spacing.md,
    paddingVertical: spacing.sm,
    marginBottom: spacing.sm,
    backgroundColor: colors.white,
    borderRadius: 16,
    overflow: 'hidden',
  },
  currentPlanCard: { backgroundColor: colors.peachLight },
  ticketDivider: { position: 'absolute', top: 12, bottom: 12, borderLeftWidth: 1,
    borderLeftColor: colors.peachBorder, borderStyle: 'dashed' },
  ticketCutout: { position: 'absolute', width: 16, height: 16, borderRadius: 8,
    backgroundColor: colors.membershipBackground },
  ticketCutoutTop: { top: -8 },
  ticketCutoutBottom: { bottom: -8 },
  planRow: {
    flexDirection: 'row',
    alignItems: 'center',
    gap: spacing.sm,
  },
  planImageFrame: { width: 120, height: 64, flexShrink: 0, alignItems: 'center', justifyContent: 'center' },
  planImageFrameCompact: { width: 96, height: 56 },
  planInfo: { flex: 1, minWidth: 0 },
  planDescription: { paddingLeft: spacing.sm, paddingTop: spacing.sm },
  planTitleRow: {
    flexDirection: 'row',
    flexWrap: 'wrap',
    alignItems: 'center',
    gap: 6,
  },
  planName: {
    fontSize: fontSize.title,
    fontWeight: fontWeight.bold,
    color: colors.textPrimary,
    flexShrink: 1,
  },
  badgePill: {
    backgroundColor: colors.peachLight,
    paddingHorizontal: 6,
    paddingVertical: 2,
    borderRadius: 6,
  },
  badgeText: {
    color: colors.peachPrimary,
    fontSize: 10,
    fontWeight: '800',
  },
  currentPill: {
    position: 'absolute',
    top: 0,
    left: spacing.md,
    zIndex: 1,
    backgroundColor: colors.peachPrimary,
    paddingHorizontal: 6,
    paddingVertical: 2,
    borderRadius: 0,
  },
  currentPillText: {
    color: colors.white,
    fontSize: fontSize.xs,
    fontWeight: '700',
  },
  priceText: {
    fontSize: fontSize.heading,
    fontWeight: fontWeight.bold,
    color: colors.peachPrimary,
    textAlign: 'right',
  },
  priceAction: { minWidth: 64, minHeight: 44, maxWidth: '100%', alignSelf: 'flex-end',
    alignItems: 'center', justifyContent: 'center', marginTop: spacing.sm },
  benefitsList: {
    gap: spacing.xs,
    marginTop: spacing.xs,
  },
  benefitText: {
    fontSize: fontSize.sm,
    color: colors.textSecondary,
    lineHeight: 19,
  },
  freeHint: {
    fontSize: fontSize.caption,
    color: colors.charcoalCard,
    lineHeight: 18,
    textAlign: 'right',
  },
});

export default SubscriptionScreen;
