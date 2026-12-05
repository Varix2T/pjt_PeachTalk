import { Text } from '../../components/common/AppText';
import React, { useEffect, useRef, useState } from 'react';
import { ActivityIndicator, Modal, ScrollView, StyleSheet, TouchableOpacity, View } from 'react-native';
import { usePreventRemove } from '@react-navigation/native';
import type { PaymentOrder, PlanTier, SavedCard, SubscriptionPlan } from '../../types/subscription';
import { useApp } from '../../state/AppContext';
import { useNotice } from '../../state/NoticeContext';
import { showNotice } from '../../state/noticeStore';
import { useNavigation, useRoute } from '../../navigation/NavigationContext';
import { describeCardDeleteError, describeSubscribeError, subscriptionService } from '../../services/subscriptionService';
import { TOSS_CLIENT_KEY } from '../../services/apiConfig';
import { clearPaymentPending, hasPendingPayment, markPaymentPending } from '../../services/paymentPending';
import type { BillingResult } from '../../services/tossBilling';
import { colors } from '../../theme/colors';
import { spacing } from '../../theme/spacing';
import { fontSize, fontWeight } from '../../theme/typography';
import { AppHeader } from '../../components/common/AppHeader';
import { PrimaryButton } from '../../components/common/PrimaryButton';
import { ConfirmDialog } from '../../components/common/ConfirmDialog';
import { TossBillingAuthModal } from '../../components/subscription/TossBillingAuthModal';

// 카드 선택값 중 "새 카드로 결제" (저장 카드 ID와 겹치지 않는 값)
const NEW_CARD = 'NEW_CARD';
// 토스 클라이언트 키가 없으면 새 카드 등록을 막는다 (.env의 EXPO_PUBLIC_TOSS_CLIENT_KEY)
const canRegisterCard = TOSS_CLIENT_KEY.length > 0;

// 결제 수단 선택 (S15P31C109-289). 구독 화면에서 고른 유료 플랜을 저장 카드 또는 새 카드(토스 카드 등록창)로 결제한다
export const SubscriptionCheckoutScreen: React.FC = () => {
  const navigation = useNavigation();
  const { params } = useRoute<{ planCode: PlanTier }>();
  const { setCurrentPlan } = useApp();
  // 결과 안내는 앱 맨 위의 안내창으로 띄운다. 안내 직후 화면을 떠나도 남아 있다 (S15P31C109-307)
  // 가벼운 안내(처리 중·삭제함)는 짧은 안내 showNotice로 띄운다
  const notice = useNotice();
  const [plan, setPlan] = useState<SubscriptionPlan | null>(null);
  const [cards, setCards] = useState<SavedCard[]>([]);
  const [selectedCard, setSelectedCard] = useState<string | null>(null);
  const [isLoading, setIsLoading] = useState(true);
  const [loadError, setLoadError] = useState<string | null>(null);
  const [isConfirmVisible, setIsConfirmVisible] = useState(false);
  const [isProcessing, setIsProcessing] = useState(false);
  // 카드 등록창을 연 주문. 값이 있으면 등록창이 열려 있다
  const [billingOrder, setBillingOrder] = useState<PaymentOrder | null>(null);
  const [isPaymentPending, setIsPaymentPending] = useState(hasPendingPayment);
  // 결제를 마치고 구독 화면으로 돌아가야 할 때 true. 처리 중 표시가 꺼진 다음에 돌아간다
  const [shouldLeave, setShouldLeave] = useState(false);
  // 삭제 확인 창에 띄운 카드 (S15P31C109-293). 값이 있으면 확인 창이 열려 있다
  const [cardToDelete, setCardToDelete] = useState<SavedCard | null>(null);
  const [isDeletingCard, setIsDeletingCard] = useState(false);
  const paymentLock = useRef(false);

  // 결제 처리 중(등록창·구독 시작 대기)에는 뒤로가기·제스처로 화면을 떠나지 않게 한다
  usePreventRemove(isProcessing, () => showNotice('결제를 처리하는 중이에요. 잠시만 기다려 주세요.'));

  // isProcessing이 false로 반영된 뒤에 나가야 위의 뒤로가기 막기에 걸리지 않는다
  useEffect(() => {
    if (shouldLeave && !isProcessing) navigation.goBack();
  }, [shouldLeave, isProcessing]);

  useEffect(() => {
    Promise.all([subscriptionService.getPlans(), subscriptionService.getCards()])
      .then(([plans, savedCards]) => {
        const target = plans.find((item) => item.id === params?.planCode && item.id !== 'FREE');
        if (!target) { setLoadError('선택한 플랜을 찾을 수 없어요. 구독 화면에서 다시 선택해 주세요.'); return; }
        setPlan(target);
        setCards(savedCards);
        setSelectedCard(savedCards.length ? savedCards[0].cardId : canRegisterCard ? NEW_CARD : null);
      })
      .catch((failure) => setLoadError(failure instanceof Error ? failure.message : '결제 정보를 불러오지 못했어요.'))
      .finally(() => setIsLoading(false));
  }, [params?.planCode]);

  const startPayment = () => {
    if (paymentLock.current) return false;
    paymentLock.current = true;
    setIsProcessing(true);
    return true;
  };
  const finishPayment = () => {
    paymentLock.current = false;
    setIsProcessing(false);
  };

  // 구독이 시작되면 안내 후 구독 화면으로 돌아간다 (구독 화면은 돌아올 때 상태를 다시 불러온다)
  const completeSubscription = (planCode: PlanTier, message: string) => {
    clearPaymentPending();
    setCurrentPlan(planCode);
    finishPayment();
    void notice.alert(message);
    setShouldLeave(true);
  };

  const handlePaymentError = (failure: unknown) => {
    const { kind, message } = describeSubscribeError(failure);
    finishPayment();
    if (kind === 'pending') { markPaymentPending(); setIsPaymentPending(true); }
    void notice.alert(message);
    // 결과를 모르거나 이미 구독 중이면 구독 화면에서 상태를 확인하게 돌려보낸다
    if (kind === 'pending' || kind === 'alreadySubscribed') setShouldLeave(true);
  };

  const handlePay = async () => {
    if (!plan || !selectedCard) return;
    if (selectedCard !== NEW_CARD) { setIsConfirmVisible(true); return; }
    // 새 카드: 주문을 만들고 카드 등록창을 연다. 결제는 등록창 결과(handleBillingResult)에서 이어진다
    if (!startPayment()) return;
    try {
      setBillingOrder(await subscriptionService.createOrder(plan.id));
    } catch (failure) {
      handlePaymentError(failure);
    }
  };

  // 저장 카드 결제는 바로 청구되므로 확인 창을 한 번 거친다
  const handleConfirmSavedCard = async () => {
    if (!plan || !selectedCard || selectedCard === NEW_CARD || !startPayment()) return;
    try {
      const subscription = await subscriptionService.subscribeWithSavedCard(plan.id, selectedCard);
      setIsConfirmVisible(false);
      completeSubscription(subscription.planCode, `${plan.name} 구독이 시작되었습니다.`);
    } catch (failure) {
      setIsConfirmVisible(false);
      handlePaymentError(failure);
    }
  };

  // 카드 등록창 결과. 성공이면 받은 authKey로 바로 구독을 시작한다 (authKey는 한 번만 쓸 수 있다)
  const handleBillingResult = async (result: BillingResult) => {
    const order = billingOrder;
    setBillingOrder(null);
    if (!order || result.type === 'cancel') { finishPayment(); return; }
    if (result.type === 'fail') { finishPayment(); void notice.alert(result.message); return; }
    try {
      const subscription = await subscriptionService.subscribeWithNewCard(order, result.authKey);
      completeSubscription(subscription.planCode, `${order.orderName} 구독이 시작되었습니다. 등록한 카드는 다음 결제에도 쓸 수 있어요.`);
    } catch (failure) {
      handlePaymentError(failure);
    }
  };

  // 서버 기준으로 카드 목록을 다시 받는다. 선택했던 카드가 사라졌으면 선택을 해제한다
  const reloadCards = async () => {
    const savedCards = await subscriptionService.getCards();
    setCards(savedCards);
    setSelectedCard((current) => current && current !== NEW_CARD && !savedCards.some((card) => card.cardId === current) ? null : current);
  };

  // 저장 카드 삭제 (S15P31C109-293). 자동 결제에 쓰는 카드(inUse)는 버튼을 막아 두고, 그 사이 상태가 바뀌면 서버의 409로 안내한다
  const handleConfirmDeleteCard = async () => {
    const card = cardToDelete;
    if (!card || isDeletingCard) return;
    setIsDeletingCard(true);
    try {
      await subscriptionService.deleteCard(card.cardId);
      setCardToDelete(null);
      showNotice(`${card.company} ${card.maskedNumber} 카드를 삭제했어요.`, { kind: 'success' });
      // 삭제는 끝났으므로 목록 갱신이 실패해도 삭제한 카드만 화면에서 뺀다
      await reloadCards().catch(() => {
        setCards((current) => current.filter((item) => item.cardId !== card.cardId));
        setSelectedCard((current) => current === card.cardId ? null : current);
      });
    } catch (failure) {
      const { message, shouldReload } = describeCardDeleteError(failure);
      setCardToDelete(null);
      void notice.alert(message);
      if (shouldReload) await reloadCards().catch(() => {});
    } finally {
      setIsDeletingCard(false);
    }
  };

  const selectedSavedCard = cards.find((card) => card.cardId === selectedCard);
  const payButtonTitle = !plan ? '결제하기'
    : selectedCard === NEW_CARD ? `카드 등록하고 ${plan.priceText} 결제하기` : `${plan.priceText} 결제하기`;

  return (
    <View style={styles.container}>
      <AppHeader title="결제 수단 선택" onBack={() => navigation.goBack()} backgroundColor={colors.membershipBackground} />

      {isLoading ? (
        <View style={styles.center}><ActivityIndicator color={colors.peachPrimary} /></View>
      ) : (
        <ScrollView style={styles.scrollView} contentContainerStyle={styles.scrollContent} showsVerticalScrollIndicator={false}>
          {loadError && <Text style={styles.errorText} accessibilityRole="alert">{loadError}</Text>}

          {plan && (
            <View style={styles.summaryBox}>
              <Text style={styles.summaryLabel}>선택한 멤버십</Text>
              <Text style={styles.summaryName}>{plan.name}</Text>
              <Text style={styles.summaryPrice}>{plan.priceText}</Text>
              <Text style={styles.summaryHint}>
                결제일부터 한 달 단위로 자동 결제돼요.
                {'\n'}구독 화면에서 언제든 해지할 수 있어요.
              </Text>
            </View>
          )}

          {isPaymentPending && (
            <View style={styles.pendingBox} accessibilityRole="alert">
              <Text style={styles.pendingTitle}>확인 중인 이전 결제가 있어요</Text>
              <Text style={styles.pendingText}>새로 결제하면 이전 결제는 나중에 승인되더라도 자동으로 취소돼요.</Text>
            </View>
          )}

          {plan && (
            <>
              <Text style={styles.sectionTitle}>결제 카드</Text>
              {cards.map((card) => (
                <View key={card.cardId} style={[styles.cardOption, styles.cardRow, selectedCard === card.cardId && styles.cardOptionSelected]}>
                  <TouchableOpacity onPress={() => setSelectedCard(card.cardId)} accessibilityRole="radio"
                    accessibilityState={{ selected: selectedCard === card.cardId }} style={styles.cardSelectArea}>
                    <Text style={styles.cardText}>{selectedCard === card.cardId ? '●' : '○'} {card.company} {card.maskedNumber}</Text>
                    {card.inUse && <Text style={styles.cardHint}>자동 결제에 사용 중이라 삭제할 수 없어요.</Text>}
                  </TouchableOpacity>
                  <TouchableOpacity onPress={() => setCardToDelete(card)} disabled={card.inUse || isProcessing || isDeletingCard}
                    accessibilityRole="button" accessibilityLabel={`${card.company} ${card.maskedNumber} 카드 삭제`}
                    accessibilityState={{ disabled: card.inUse || isProcessing || isDeletingCard }}
                    style={styles.cardDeleteButton}>
                    <Text style={[styles.cardDeleteText, (card.inUse || isProcessing || isDeletingCard) && styles.cardDeleteTextDisabled]}>삭제</Text>
                  </TouchableOpacity>
                </View>
              ))}
              {canRegisterCard ? (
                <TouchableOpacity onPress={() => setSelectedCard(NEW_CARD)} accessibilityRole="radio"
                  accessibilityState={{ selected: selectedCard === NEW_CARD }}
                  style={[styles.cardOption, selectedCard === NEW_CARD && styles.cardOptionSelected]}>
                  <Text style={styles.cardText}>{selectedCard === NEW_CARD ? '●' : '○'} 새 카드로 결제</Text>
                  <Text style={styles.cardHint}>토스페이먼츠 카드 등록창이 열려요. 등록한 카드는 다음 결제에도 쓸 수 있어요.</Text>
                </TouchableOpacity>
              ) : (
                !cards.length && <Text style={styles.cardHint}>등록된 카드가 없어요. 새 카드 등록은 준비 중입니다.</Text>
              )}
            </>
          )}
        </ScrollView>
      )}

      {plan && (
        <View style={styles.footer}>
          <PrimaryButton title={payButtonTitle} onPress={handlePay} disabled={!selectedCard || isProcessing}
            isLoading={isProcessing && !isConfirmVisible} />
        </View>
      )}

      <ConfirmDialog
        visible={isConfirmVisible}
        title="결제 확인"
        message={plan && selectedSavedCard
          ? `${selectedSavedCard.company} ${selectedSavedCard.maskedNumber} 카드로 ${plan.name} (${plan.priceText})을 결제하고 자동 갱신 구독을 시작할까요?`
          : ''}
        confirmText="결제하기"
        cancelText="취소"
        onConfirm={handleConfirmSavedCard}
        isLoading={isProcessing}
        onCancel={() => { if (!isProcessing) setIsConfirmVisible(false); }}
      />

      <ConfirmDialog
        visible={cardToDelete !== null}
        title="카드 삭제"
        message={cardToDelete ? `${cardToDelete.company} ${cardToDelete.maskedNumber} 카드를 삭제할까요? 다음 결제부터 이 카드를 쓸 수 없어요.` : ''}
        confirmText="삭제"
        cancelText="취소"
        isDestructive
        onConfirm={handleConfirmDeleteCard}
        isLoading={isDeletingCard}
        onCancel={() => { if (!isDeletingCard) setCardToDelete(null); }}
      />

      {billingOrder && (
        <TossBillingAuthModal visible customerKey={billingOrder.customerKey} onResult={handleBillingResult} />
      )}

      {/* 등록창이 닫힌 뒤 구독 시작을 기다리는 동안(최대 60초) 진행 표시 */}
      <Modal visible={isProcessing && !isConfirmVisible && !billingOrder} transparent animationType="fade" onRequestClose={() => {}}>
        <View style={styles.processingOverlay}>
          <View style={styles.processingBox}>
            <ActivityIndicator color={colors.peachPrimary} />
            <Text style={styles.processingText}>결제를 처리하는 중이에요. 앱을 닫지 말고 잠시만 기다려 주세요.</Text>
          </View>
        </View>
      </Modal>
    </View>
  );
};

const styles = StyleSheet.create({
  container: { flex: 1, backgroundColor: colors.membershipBackground },
  center: { flex: 1, alignItems: 'center', justifyContent: 'center' },
  scrollView: { flex: 1 },
  scrollContent: { padding: spacing.lg, paddingTop: spacing.sm, paddingBottom: spacing.xxl },
  errorText: { color: colors.textSecondary, marginBottom: spacing.md },
  summaryBox: {
    backgroundColor: '#FFFFFF',
    borderRadius: 18,
    padding: spacing.lg,
    marginBottom: spacing.lg,
    borderWidth: 1.5,
    borderColor: colors.peachPrimary,
  },
  summaryLabel: { fontSize: fontSize.caption, color: colors.textSecondary },
  summaryName: { fontSize: fontSize.title, fontWeight: fontWeight.bold, color: colors.textPrimary, marginTop: 4 },
  summaryPrice: { fontSize: fontSize.base, fontWeight: fontWeight.bold, color: colors.textPrimary, marginTop: 2 },
  summaryHint: { fontSize: fontSize.caption, color: colors.textSecondary, marginTop: spacing.sm },
  pendingBox: { backgroundColor: colors.peachLight, borderRadius: 14, padding: spacing.md, marginBottom: spacing.lg },
  pendingTitle: { fontSize: fontSize.base, fontWeight: fontWeight.bold, color: colors.textPrimary },
  pendingText: { fontSize: fontSize.sm, color: colors.textSecondary, marginTop: 4, lineHeight: 19 },
  sectionTitle: { fontSize: fontSize.base, fontWeight: fontWeight.bold, color: colors.textPrimary, marginBottom: spacing.sm },
  cardOption: {
    backgroundColor: '#FFFFFF',
    borderRadius: 14,
    padding: spacing.md,
    marginBottom: spacing.sm,
    borderWidth: 1.5,
    borderColor: colors.borderLight,
  },
  cardOptionSelected: { borderColor: colors.peachPrimary },
  cardRow: { flexDirection: 'row', alignItems: 'center' },
  cardSelectArea: { flex: 1 },
  cardDeleteButton: { paddingVertical: spacing.xs, paddingLeft: spacing.md },
  cardDeleteText: { fontSize: fontSize.sm, fontWeight: fontWeight.bold, color: colors.textSecondary },
  cardDeleteTextDisabled: { color: colors.borderLight },
  cardText: { fontSize: fontSize.base, color: colors.textPrimary },
  cardHint: { fontSize: fontSize.caption, color: colors.textSecondary, marginTop: 4 },
  footer: {
    padding: spacing.lg,
    backgroundColor: colors.membershipBackground,
  },
  processingOverlay: {
    flex: 1,
    backgroundColor: 'rgba(0, 0, 0, 0.4)',
    justifyContent: 'center',
    alignItems: 'center',
    padding: spacing.xl,
  },
  processingBox: { backgroundColor: '#FFFFFF', borderRadius: 18, padding: spacing.xl, alignItems: 'center', maxWidth: 300 },
  processingText: { marginTop: spacing.md, fontSize: fontSize.sm, color: colors.textSecondary, textAlign: 'center' },
});

export default SubscriptionCheckoutScreen;
