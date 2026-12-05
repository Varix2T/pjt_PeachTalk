package com.peachfive.peachtalk.subscription;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.peachfive.peachtalk.common.config.ClockConfig;
import com.peachfive.peachtalk.common.exception.BusinessException;
import com.peachfive.peachtalk.common.exception.ErrorCode;
import com.peachfive.peachtalk.subscription.dto.BillingPaymentRequest;
import com.peachfive.peachtalk.subscription.dto.CreateOrderResponse;
import com.peachfive.peachtalk.subscription.dto.IssuedCard;
import com.peachfive.peachtalk.subscription.dto.MySubscriptionResponse;
import com.peachfive.peachtalk.subscription.dto.StartSubscriptionRequest;
import com.peachfive.peachtalk.subscription.entity.AutoRenewal;
import com.peachfive.peachtalk.subscription.entity.AutoRenewalStatus;
import com.peachfive.peachtalk.subscription.entity.BillingKey;
import com.peachfive.peachtalk.subscription.entity.Payment;
import com.peachfive.peachtalk.subscription.entity.PaymentStatus;
import com.peachfive.peachtalk.subscription.entity.Subscription;
import com.peachfive.peachtalk.subscription.exception.PaymentDeclinedException;
import com.peachfive.peachtalk.subscription.repository.AutoRenewalRepository;
import com.peachfive.peachtalk.subscription.repository.BillingKeyRepository;
import com.peachfive.peachtalk.subscription.repository.PaymentRepository;
import com.peachfive.peachtalk.subscription.repository.SubscriptionRepository;
import com.peachfive.peachtalk.subscription.service.FakePaymentGateway;
import com.peachfive.peachtalk.subscription.service.FakePaymentGateway.NextCall;
import com.peachfive.peachtalk.subscription.service.PaymentOrderService;
import com.peachfive.peachtalk.subscription.service.SubscriptionPeriods;
import com.peachfive.peachtalk.subscription.service.SubscriptionStartService;
import com.peachfive.peachtalk.user.entity.Member;
import com.peachfive.peachtalk.user.repository.MemberRepository;
import jakarta.persistence.EntityManager;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.annotation.Transactional;

// SUB-4 구독 시작. 가짜 결제 연결부로 새 카드·저장 카드·거절·통신 실패·재요청·남의 주문/카드를 확인한다
// @Transactional: 테스트마다 끝나면 롤백된다. 가짜 연결부의 메모리도 테스트마다 비운다
@SpringBootTest
@Transactional
class SubscriptionStartServiceTest {

    private static final String AUTH_KEY = "test-auth-key";

    @Autowired private SubscriptionStartService subscriptionStartService;
    @Autowired private PaymentOrderService paymentOrderService;
    @Autowired private FakePaymentGateway fakeGateway;
    @Autowired private MemberRepository memberRepository;
    @Autowired private PaymentRepository paymentRepository;
    @Autowired private BillingKeyRepository billingKeyRepository;
    @Autowired private AutoRenewalRepository autoRenewalRepository;
    @Autowired private SubscriptionRepository subscriptionRepository;
    @Autowired private EntityManager entityManager;

    private Long memberId;

    @BeforeEach
    void setUp() {
        fakeGateway.reset();
        memberId = newMemberId();
    }

    private Long newMemberId() {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        Long id = memberRepository.saveAndFlush(new Member("start-" + suffix + "@example.com", "hashed",
                "s" + suffix, LocalDate.of(2001, 3, 14), null)).getId();
        subscriptionRepository.saveAndFlush(Subscription.free(id));
        return id;
    }

    private CreateOrderResponse order(String planCode) {
        return paymentOrderService.createOrder(memberId, planCode);
    }

    private StartSubscriptionRequest newCard(CreateOrderResponse order) {
        return new StartSubscriptionRequest(order.orderId(), order.customerKey(), AUTH_KEY, null);
    }

    private StartSubscriptionRequest savedCard(CreateOrderResponse order, Long cardId) {
        return new StartSubscriptionRequest(order.orderId(), null, null, cardId);
    }

    // 예전에 등록해 둔 카드 (가짜 연결부에도 빌링키가 있어야 결제된다)
    private BillingKey registeredCard(Long ownerId, String customerKey) {
        IssuedCard issued = fakeGateway.issueBillingKey(customerKey, "earlier-auth-key");
        return billingKeyRepository.saveAndFlush(
                new BillingKey(ownerId, issued.billingKey(), issued.cardCompany(), issued.cardMaskedNumber()));
    }

    private Payment payment(String orderId) {
        entityManager.flush();
        entityManager.clear();
        return paymentRepository.findByOrderId(orderId).orElseThrow();
    }

    private List<BillingKey> cards() {
        return billingKeyRepository.findAllByMemberIdOrderByIdDesc(memberId);
    }

    private static void assertError(Runnable call, ErrorCode code) {
        assertThatThrownBy(call::run)
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(code);
    }

    private static void assertError(Runnable call, ErrorCode code, String message) {
        assertThatThrownBy(call::run)
                .isInstanceOf(BusinessException.class)
                .hasMessage(message)
                .extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(code);
    }

    // ── 성공 ─────────────────────────────────────

    @Test
    void newCard_startsSubscription_fromMidnightOfPaidDay() {
        CreateOrderResponse order = order("PRO");

        MySubscriptionResponse me = subscriptionStartService.start(memberId, newCard(order));

        OffsetDateTime todayMidnight = LocalDate.now(ClockConfig.KST).atTime(LocalTime.MIDNIGHT)
                .atZone(ClockConfig.KST).toOffsetDateTime();
        assertThat(me.planCode()).isEqualTo("PRO");
        assertThat(me.status()).isEqualTo("ACTIVE");
        assertThat(me.autoRenew()).isTrue();
        assertThat(me.startedAt()).isAtSameInstantAs(todayMidnight);
        assertThat(me.expiresAt()).isAtSameInstantAs(SubscriptionPeriods.oneMonthAfter(todayMidnight));
        assertThat(me.nextBillingAt()).isAtSameInstantAs(me.expiresAt());
        assertThat(me.card().company()).isEqualTo(FakePaymentGateway.CARD_COMPANY);
        assertThat(me.card().maskedNumber()).isEqualTo(FakePaymentGateway.CARD_MASKED_NUMBER);

        // 카드 저장 → 계약 → 결제 승인(계약·카드 연결)
        assertThat(cards()).hasSize(1);
        assertThat(me.card().cardId()).isEqualTo(cards().get(0).getId());
        AutoRenewal contract = autoRenewalRepository.findLiveByMemberId(memberId).orElseThrow();
        assertThat(contract.getStatus()).isEqualTo(AutoRenewalStatus.ACTIVE);
        assertThat(contract.getCurrentPeriodNo()).isEqualTo(1);
        assertThat(contract.getBillingKeyId()).isEqualTo(me.card().cardId());

        Payment paid = payment(order.orderId());
        assertThat(paid.getStatus()).isEqualTo(PaymentStatus.APPROVED);
        assertThat(paid.getAutoRenewalId()).isEqualTo(contract.getId());
        assertThat(paid.getProviderPaymentKey()).isNotBlank();
        assertThat(paid.getCardCompany()).isEqualTo(FakePaymentGateway.CARD_COMPANY);
    }

    @Test
    void savedCard_startsSubscription_withoutNewCard() {
        CreateOrderResponse order = order("MAX");
        BillingKey card = registeredCard(memberId, order.customerKey());

        MySubscriptionResponse me = subscriptionStartService.start(memberId, savedCard(order, card.getId()));

        assertThat(me.planCode()).isEqualTo("MAX");
        assertThat(me.card().cardId()).isEqualTo(card.getId());
        assertThat(cards()).hasSize(1);
        assertThat(payment(order.orderId()).getStatus()).isEqualTo(PaymentStatus.APPROVED);
    }

    @Test
    void chargesOrderAmount_evenIfPriceChangedAfterOrder() {
        CreateOrderResponse order = order("PRO");
        entityManager.createNativeQuery("UPDATE plans SET monthly_price = 5900 WHERE code = 'PRO'").executeUpdate();
        entityManager.clear();

        subscriptionStartService.start(memberId, newCard(order));

        assertThat(fakeGateway.findPaymentByOrderId(order.orderId()).orElseThrow().amount()).isEqualTo(4900);
    }

    // ── 같은 주문 재요청 ───────────────────────────

    @Test
    void approvedOrder_again_returnsSameResult_withoutPayingTwice() {
        CreateOrderResponse order = order("PRO");
        MySubscriptionResponse first = subscriptionStartService.start(memberId, newCard(order));

        // 연타: 다음 결제 호출이 거절이라도 연결부를 다시 부르지 않으므로 그대로 성공
        fakeGateway.nextCall(NextCall.DECLINE);
        MySubscriptionResponse second = subscriptionStartService.start(memberId, newCard(order));

        assertThat(second).isEqualTo(first);
        assertThat(cards()).hasSize(1);
    }

    @Test
    void failedOrder_again_is402_withoutCallingGateway() {
        CreateOrderResponse order = order("PRO");
        BillingKey card = registeredCard(memberId, order.customerKey());
        fakeGateway.nextCall(NextCall.DECLINE);
        assertError(() -> subscriptionStartService.start(memberId, savedCard(order, card.getId())),
                ErrorCode.PAYMENT_FAILED);

        // 다른 카드로 같은 주문 재요청 → 그래도 402 (새 주문이 필요)
        assertError(() -> subscriptionStartService.start(memberId, newCard(order)), ErrorCode.PAYMENT_FAILED);
        assertThat(cards()).hasSize(1);   // 새 카드를 발급하지 않았다
    }

    // ── 거절 (402) ─────────────────────────────────

    @Test
    void declinedPayment_marksOrderFailed_andStartsNothing() {
        CreateOrderResponse order = order("PRO");
        BillingKey card = registeredCard(memberId, order.customerKey());
        fakeGateway.nextCall(NextCall.DECLINE);

        assertThatThrownBy(() -> subscriptionStartService.start(memberId, savedCard(order, card.getId())))
                .isInstanceOf(PaymentDeclinedException.class);

        Payment failed = payment(order.orderId());
        assertThat(failed.getStatus()).isEqualTo(PaymentStatus.FAILED);
        assertThat(failed.getFailureCode()).isEqualTo("REJECT_CARD_PAYMENT");
        assertThat(autoRenewalRepository.findLiveByMemberId(memberId)).isEmpty();
        assertThat(subscriptionRepository
                .findFirstByMemberIdAndPlanCodeNotAndExpiresAtAfterOrderByExpiresAtDesc(memberId, "FREE",
                        OffsetDateTime.now())).isEmpty();
    }

    @Test
    void newCardRegistered_butPaymentDeclined_keepsCard() {
        CreateOrderResponse order = order("PRO");
        // 가짜 연결부에 이 주문번호의 거절 결과를 먼저 남겨 둔다 → 카드 발급은 되고 결제만 거절된다
        fakeGateway.nextCall(NextCall.DECLINE);
        assertThatThrownBy(() -> fakeGateway.payWithBillingKey(new BillingPaymentRequest("none",
                order.customerKey(), order.orderId(), "피치톡 Pro 1개월", 4900)))
                .isInstanceOf(PaymentDeclinedException.class);

        assertError(() -> subscriptionStartService.start(memberId, newCard(order)), ErrorCode.PAYMENT_FAILED);

        assertThat(cards()).hasSize(1);
        assertThat(fakeGateway.hasBillingKey(cards().get(0).getBillingKey())).isTrue();
        assertThat(payment(order.orderId()).getStatus()).isEqualTo(PaymentStatus.FAILED);
    }

    @Test
    void cardRegistrationDeclined_keepsOrderReady_soAnotherCardCanBeTried() {
        CreateOrderResponse order = order("PRO");
        fakeGateway.nextCall(NextCall.DECLINE);   // 카드 등록 거절

        assertError(() -> subscriptionStartService.start(memberId, newCard(order)), ErrorCode.PAYMENT_FAILED);
        assertThat(cards()).isEmpty();
        assertThat(payment(order.orderId()).getStatus()).isEqualTo(PaymentStatus.READY);

        // 다른 카드로 같은 주문 다시 → 성공
        assertThat(subscriptionStartService.start(memberId, newCard(order)).planCode()).isEqualTo("PRO");
    }

    // ── 통신 실패 (502) ─────────────────────────────

    @Test
    void gatewayUnavailable_keepsOrderReady_andRetrySucceeds() {
        CreateOrderResponse order = order("PRO");
        BillingKey card = registeredCard(memberId, order.customerKey());
        fakeGateway.nextCall(NextCall.UNAVAILABLE);

        assertError(() -> subscriptionStartService.start(memberId, savedCard(order, card.getId())),
                ErrorCode.PG_UNAVAILABLE);
        assertThat(payment(order.orderId()).getStatus()).isEqualTo(PaymentStatus.READY);
        assertThat(autoRenewalRepository.findLiveByMemberId(memberId)).isEmpty();

        assertThat(subscriptionStartService.start(memberId, savedCard(order, card.getId())).planCode())
                .isEqualTo("PRO");
    }

    @Test
    void approvedButNoResponse_retryGetsSameApproval_notASecondCharge() {
        CreateOrderResponse order = order("PRO");
        BillingKey card = registeredCard(memberId, order.customerKey());
        fakeGateway.nextCall(NextCall.APPROVE_BUT_UNAVAILABLE);

        assertError(() -> subscriptionStartService.start(memberId, savedCard(order, card.getId())),
                ErrorCode.PG_UNAVAILABLE);
        String chargedKey = fakeGateway.findPaymentByOrderId(order.orderId()).orElseThrow().providerPaymentKey();

        subscriptionStartService.start(memberId, savedCard(order, card.getId()));

        assertThat(payment(order.orderId()).getProviderPaymentKey()).isEqualTo(chargedKey);
    }

    // ── 남의 주문·카드, 없는 주문 (404) ─────────────────

    @Test
    void otherMembersOrder_is404() {
        CreateOrderResponse othersOrder = order("PRO");
        Long me = newMemberId();
        CreateOrderResponse myOrder = paymentOrderService.createOrder(me, "PRO");   // 내 customerKey는 있음

        assertError(() -> subscriptionStartService.start(me,
                new StartSubscriptionRequest(othersOrder.orderId(), myOrder.customerKey(), AUTH_KEY, null)),
                ErrorCode.ORDER_NOT_FOUND);
    }

    @Test
    void otherMembersCard_is404() {
        CreateOrderResponse order = order("PRO");
        Long other = newMemberId();
        CreateOrderResponse othersOrder = paymentOrderService.createOrder(other, "PRO");
        BillingKey othersCard = registeredCard(other, othersOrder.customerKey());

        assertError(() -> subscriptionStartService.start(memberId, savedCard(order, othersCard.getId())),
                ErrorCode.CARD_NOT_FOUND);
        assertThat(payment(order.orderId()).getStatus()).isEqualTo(PaymentStatus.READY);
    }

    @Test
    void unknownOrder_is404() {
        CreateOrderResponse order = order("PRO");

        assertError(() -> subscriptionStartService.start(memberId,
                new StartSubscriptionRequest("ord_nope", order.customerKey(), AUTH_KEY, null)),
                ErrorCode.ORDER_NOT_FOUND);
    }

    @Test
    void memberWhoNeverOrdered_is404() {
        assertError(() -> subscriptionStartService.start(memberId,
                new StartSubscriptionRequest("ord_nope", "cus-x", AUTH_KEY, null)), ErrorCode.ORDER_NOT_FOUND);
    }

    // ── 요청 오류 (400)·이미 구독 중 (409) ─────────────

    @Test
    void bothOrNeitherCard_is400() {
        CreateOrderResponse order = order("PRO");

        assertError(() -> subscriptionStartService.start(memberId,
                new StartSubscriptionRequest(order.orderId(), order.customerKey(), AUTH_KEY, 1L)),
                ErrorCode.VALIDATION_FAILED, "새 카드(authKey)와 저장된 카드(cardId) 중 하나만 보내 주세요.");
        assertError(() -> subscriptionStartService.start(memberId,
                new StartSubscriptionRequest(order.orderId(), order.customerKey(), null, null)),
                ErrorCode.VALIDATION_FAILED, "새 카드(authKey)와 저장된 카드(cardId) 중 하나만 보내 주세요.");
    }

    @Test
    void wrongCustomerKey_is400_beforeCallingToss() {
        CreateOrderResponse order = order("PRO");

        assertError(() -> subscriptionStartService.start(memberId,
                new StartSubscriptionRequest(order.orderId(), "cus-someone-else", AUTH_KEY, null)),
                ErrorCode.VALIDATION_FAILED, "결제 정보가 올바르지 않습니다. 처음부터 다시 시도해 주세요.");
        assertThat(cards()).isEmpty();
    }

    @Test
    void orderOlderThan30Minutes_is400() {
        CreateOrderResponse order = order("PRO");
        entityManager.flush();
        entityManager.createNativeQuery("UPDATE payments SET created_at = now() - interval '31 minutes' "
                + "WHERE order_id = :orderId").setParameter("orderId", order.orderId()).executeUpdate();
        entityManager.clear();

        assertError(() -> subscriptionStartService.start(memberId, newCard(order)),
                ErrorCode.VALIDATION_FAILED, "결제 정보가 올바르지 않습니다. 처음부터 다시 시도해 주세요.");
    }

    @Test
    void orderJustUnder30Minutes_isStillValid() {
        CreateOrderResponse order = order("PRO");
        entityManager.flush();
        entityManager.createNativeQuery("UPDATE payments SET created_at = now() - interval '29 minutes' "
                + "WHERE order_id = :orderId").setParameter("orderId", order.orderId()).executeUpdate();
        entityManager.clear();

        assertThat(subscriptionStartService.start(memberId, newCard(order)).planCode()).isEqualTo("PRO");
    }

    @Test
    void secondOrder_afterSubscribing_is409() {
        // 주문 두 개를 미리 만들어 두고 하나로 구독 시작 → 남은 주문으로 또 시작하면 409
        CreateOrderResponse first = order("PRO");
        CreateOrderResponse second = order("MAX");
        subscriptionStartService.start(memberId, newCard(first));

        assertError(() -> subscriptionStartService.start(memberId, newCard(second)), ErrorCode.ALREADY_SUBSCRIBED);
        assertThat(payment(second.orderId()).getStatus()).isEqualTo(PaymentStatus.READY);
        assertThat(cards()).hasSize(1);
    }
}
