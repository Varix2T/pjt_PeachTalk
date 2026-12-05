// 결제 내역: 상단의 내 구독 정보·해지(GET /subscriptions/me, POST /subscriptions/me/cancel, S15P31C109-290)와
// 내 결제 내역 목록(GET /payments, S15P31C109-291). 목록은 끝까지 내리면 다음 페이지를 이어 붙인다
// 즉시 해지(S15P31C109-388)가 끝나면 목록을 처음부터 다시 불러와 환불 표시를 보여 준다
import { Text } from '../../components/common/AppText';
import React, { useCallback, useEffect, useRef, useState } from 'react';
import { View, StyleSheet, FlatList, ActivityIndicator, TouchableOpacity } from 'react-native';
import { useFocusEffect } from '@react-navigation/native';
import type { MySubscription, PaymentHistoryItem, PlanTier, RefundStatus, SubscriptionPlan } from '../../types/subscription';
import { formatServerDate, formatServerDateTime, subscriptionService } from '../../services/subscriptionService';
import { useApp } from '../../state/AppContext';
import { colors } from '../../theme/colors';
import { spacing } from '../../theme/spacing';
import { fontSize, fontWeight } from '../../theme/typography';
import { AppHeader } from '../../components/common/AppHeader';
import { useNavigation } from '../../navigation/NavigationContext';
import { EmptyState, ErrorState, LoadingState } from '../../components/common/FeedbackStates';
import { PrimaryButton } from '../../components/common/PrimaryButton';
import { MySubscriptionCard } from '../../components/subscription/MySubscriptionCard';

// 즉시 해지 환불 배지 (S15P31C109-388). 금액은 보여 주지 않는다 (서버도 상태만 준다)
// 실패도 표시한다: 아무 표시 없이 두면 환불된 결제처럼 보일 수 있어서
const REFUND_BADGE: Record<RefundStatus, { label: string; tone: 'done' | 'pending' | 'failed' }> = {
  DONE: { label: '환불 완료', tone: 'done' },
  REQUESTED: { label: '환불 처리 중', tone: 'pending' },
  FAILED: { label: '환불 실패', tone: 'failed' },
};

const errorMessage = (failure: unknown) => failure instanceof Error && failure.message ? failure.message : '결제 내역을 불러오지 못했어요.';

// 결제 한 건의 카드 표시. 카드 정보가 없으면 null (줄을 생략한다)
const cardText = (card: PaymentHistoryItem['card']) => {
  const text = [card?.company, card?.maskedNumber].filter(Boolean).join(' ');
  return text || null;
};

export const PaymentHistoryScreen: React.FC = () => {
  const navigation = useNavigation();
  const { setCurrentPlan } = useApp();
  const [plans, setPlans] = useState<SubscriptionPlan[]>([]);
  const [subscription, setSubscription] = useState<MySubscription | null>(null);
  const [loadError, setLoadError] = useState<string | null>(null);

  // 결제 내역 목록
  const [history, setHistory] = useState<PaymentHistoryItem[]>([]);
  const [hasNext, setHasNext] = useState(false);
  const [isFirstLoading, setIsFirstLoading] = useState(true);
  const [firstError, setFirstError] = useState<string | null>(null);
  const [isMoreLoading, setIsMoreLoading] = useState(false);
  const [moreError, setMoreError] = useState<string | null>(null);
  const [expandedPaymentId, setExpandedPaymentId] = useState<string | null>(null);
  const nextPage = useRef(0);
  const loadingLock = useRef(false);

  // 첫 페이지부터 다시 불러온다
  const loadFirstPage = async () => {
    if (loadingLock.current) return;
    loadingLock.current = true;
    setIsFirstLoading(true);
    setFirstError(null);
    setMoreError(null);
    try {
      const result = await subscriptionService.getPaymentHistory(0);
      setHistory(result.items);
      setHasNext(result.hasNext);
      nextPage.current = 1;
    } catch (failure) {
      setFirstError(errorMessage(failure));
    } finally {
      loadingLock.current = false;
      setIsFirstLoading(false);
    }
  };

  // 다음 페이지를 이어 붙인다. 실패하면 목록 아래에 다시 시도 버튼을 보여 주고,
  // 스크롤로는 다시 부르지 않는다 (retry: 다시 시도 버튼으로 부를 때만 true)
  const loadNextPage = async (retry = false) => {
    if (loadingLock.current || !hasNext || (moreError && !retry)) return;
    loadingLock.current = true;
    setMoreError(null);
    setIsMoreLoading(true);
    try {
      const result = await subscriptionService.getPaymentHistory(nextPage.current);
      // 페이지 사이에 새 결제가 생기면 같은 결제가 다시 올 수 있어 paymentId로 거른다
      setHistory((previous) => {
        const seen = new Set(previous.map((item) => item.paymentId));
        return [...previous, ...result.items.filter((item) => !seen.has(item.paymentId))];
      });
      setHasNext(result.hasNext);
      nextPage.current += 1;
    } catch (failure) {
      setMoreError(errorMessage(failure));
    } finally {
      loadingLock.current = false;
      setIsMoreLoading(false);
    }
  };


  const applySubscription = (current: MySubscription) => {
    setSubscription(current);
    setCurrentPlan(current.planCode);
  };

  const refreshSubscription = async () => {
    applySubscription(await subscriptionService.getMySubscription());
  };

  useEffect(() => {
    loadFirstPage();
    // 플랜 이름 표시용. 못 불러와도 플랜 코드로 보여 준다
    subscriptionService.getPlans().then(setPlans).catch(() => {});
  }, []);

  // 들어올 때마다 내 구독 정보를 다시 불러온다
  useFocusEffect(useCallback(() => {
    refreshSubscription()
      .then(() => setLoadError(null))
      .catch((failure) => setLoadError(failure instanceof Error ? failure.message : '구독 정보를 불러오지 못했습니다.'));
  }, []));

  const planName = (code: PlanTier) => plans.find((plan) => plan.id === code)?.name ?? code;

  const header = (
    <>
      {loadError && <Text style={styles.errorText} accessibilityRole="alert">{loadError}</Text>}
      {subscription && (
        <>
          <Text style={styles.sectionLabel}>내 구독</Text>
          <MySubscriptionCard subscription={subscription} planName={planName}
            onChanged={applySubscription} onReload={refreshSubscription}
            onTerminated={() => { void loadFirstPage(); }} />
        </>
      )}
    </>
  );

  return (
    <View style={styles.container}>
      <AppHeader
        title="결제 내역"
        onBack={() => navigation.goBack()}
        backgroundColor={colors.white}
      />

      <FlatList
        data={history}
        keyExtractor={(item) => item.paymentId}
        contentContainerStyle={styles.listContent}
        ListHeaderComponent={header}
        ListEmptyComponent={
          isFirstLoading ? <LoadingState message="결제 내역을 불러오고 있어요." />
            : firstError ? <ErrorState message={firstError} onRetry={loadFirstPage} />
            : (
              <EmptyState
                icon="credit-card"
                title="결제 내역이 없습니다"
                description="구독 멤버십 결제 내역이 여기에 표시됩니다."
              />
            )
        }
        ListFooterComponent={
          isMoreLoading ? <ActivityIndicator style={styles.footer} color={colors.peachPrimary} />
            : moreError ? (
              <View style={styles.footer}>
                <Text style={styles.footerError} accessibilityRole="alert">{moreError}</Text>
                <PrimaryButton title="다시 시도" variant="secondary" size="sm" onPress={() => loadNextPage(true)} />
              </View>
            ) : null
        }
        onEndReached={() => { loadNextPage(); }}
        onEndReachedThreshold={0.5}
        renderItem={({ item }) => {
          const card = cardText(item.card);
          const expanded = expandedPaymentId === item.paymentId;
          const refund = item.refundStatus ? REFUND_BADGE[item.refundStatus] : null;
          return (
            <View style={styles.historyEntry}>
              <Text style={styles.dateText}>{formatServerDate(item.approvedAt)}</Text>
              <View style={styles.historyRow}>
                <Text style={styles.typeBadge}>결제</Text>
                {refund && <Text style={[styles.refundBadge, styles[`refund_${refund.tone}`]]}>{refund.label}</Text>}
                <Text style={styles.planName}>{item.orderName}</Text>
                <TouchableOpacity style={styles.detailsButton}
                  onPress={() => setExpandedPaymentId(expanded ? null : item.paymentId)}
                  accessibilityRole="button" accessibilityLabel={`${item.orderName} 결제 상세 보기`}
                  accessibilityState={{ expanded }}>
                  <Text style={styles.detailsButtonText}>{expanded ? '접기' : '자세히 보기'}</Text>
                </TouchableOpacity>
              </View>
              {expanded && <View style={styles.paymentDetails}>
                <Text style={styles.detailText}>결제 금액 {item.amount.toLocaleString('ko-KR')}원</Text>
                <Text style={styles.detailText}>결제 일시 {formatServerDateTime(item.approvedAt)}</Text>
                {card && <Text style={styles.detailText}>결제 카드 {card}</Text>}
              </View>}
            </View>
          );
        }}
      />
    </View>
  );
};

const styles = StyleSheet.create({
  container: {
    flex: 1,
    backgroundColor: colors.white,
  },
  listContent: {
    padding: spacing.lg,
    paddingTop: spacing.sm,
    flexGrow: 1,
  },
  errorText: {
    fontSize: fontSize.sm,
    color: colors.textSecondary,
    marginBottom: spacing.md,
  },
  // 내 구독 정보 아래, 결제 내역 목록이 시작됨을 알리는 구분 글씨
  sectionLabel: {
    fontSize: fontSize.sm,
    fontWeight: fontWeight.bold,
    color: colors.textMuted,
    marginBottom: spacing.sm,
    marginLeft: 2,
  },
  historyEntry: {
    paddingVertical: spacing.lg,
    borderBottomWidth: StyleSheet.hairlineWidth,
    borderBottomColor: colors.borderLight,
  },
  historyRow: {
    flexDirection: 'row',
    flexWrap: 'wrap',
    alignItems: 'center',
    gap: spacing.sm,
  },
  planName: {
    flex: 1,
    minWidth: 80,
    fontSize: fontSize.base,
    lineHeight: 22,
    fontWeight: fontWeight.bold,
    color: colors.textPrimary,
  },
  typeBadge: {
    fontSize: fontSize.xs,
    color: colors.textPrimary,
    fontWeight: fontWeight.bold,
    backgroundColor: colors.backgroundTertiary,
    paddingHorizontal: 10,
    paddingVertical: 5,
    borderRadius: 16,
    overflow: 'hidden',
  },
  // 환불 배지: "결제" 배지와 같은 모양, 상태별 색 (완료 초록 · 처리 중 주황 · 실패 빨강)
  refundBadge: {
    fontSize: fontSize.xs,
    fontWeight: fontWeight.bold,
    paddingHorizontal: 10,
    paddingVertical: 5,
    borderRadius: 16,
    overflow: 'hidden',
  },
  refund_done: { color: '#047857', backgroundColor: '#D1FAE5' },
  refund_pending: { color: '#9A3412', backgroundColor: '#FCE9DF' },
  refund_failed: { color: '#B91C1C', backgroundColor: colors.errorLight },
  detailsButton: { minHeight: 44, justifyContent: 'center', paddingLeft: spacing.xs },
  detailsButtonText: { fontSize: fontSize.sm, fontWeight: fontWeight.semibold, color: colors.textSecondary, textDecorationLine: 'underline' },
  paymentDetails: { marginTop: spacing.sm, gap: spacing.xs },
  detailText: {
    fontSize: fontSize.sm,
    lineHeight: 20,
    color: colors.textSecondary,
  },
  footer: {
    paddingVertical: spacing.md,
    alignItems: 'center',
  },
  footerError: {
    fontSize: fontSize.sm,
    color: colors.textSecondary,
    marginBottom: spacing.sm,
  },
  dateText: {
    fontSize: fontSize.base,
    color: colors.textSecondary,
    marginBottom: spacing.sm,
  },
});

export default PaymentHistoryScreen;
