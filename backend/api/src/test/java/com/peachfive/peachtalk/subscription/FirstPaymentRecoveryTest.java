package com.peachfive.peachtalk.subscription;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;

import com.peachfive.peachtalk.subscription.dto.ApprovedPayment;
import com.peachfive.peachtalk.subscription.dto.BillingPaymentRequest;
import com.peachfive.peachtalk.subscription.dto.CreateOrderResponse;
import com.peachfive.peachtalk.subscription.dto.IssuedCard;
import com.peachfive.peachtalk.subscription.dto.PaymentLookup;
import com.peachfive.peachtalk.subscription.dto.StartSubscriptionRequest;
import com.peachfive.peachtalk.subscription.entity.AutoRenewal;
import com.peachfive.peachtalk.subscription.entity.BillingKey;
import com.peachfive.peachtalk.subscription.entity.Payment;
import com.peachfive.peachtalk.subscription.entity.PaymentCustomer;
import com.peachfive.peachtalk.subscription.entity.Subscription;
import com.peachfive.peachtalk.subscription.exception.PaymentCancelRejectedException;
import com.peachfive.peachtalk.subscription.exception.PaymentGatewayUnavailableException;
import com.peachfive.peachtalk.subscription.repository.AutoRenewalRepository;
import com.peachfive.peachtalk.subscription.repository.BillingKeyRepository;
import com.peachfive.peachtalk.subscription.repository.PaymentCustomerRepository;
import com.peachfive.peachtalk.subscription.repository.PaymentRepository;
import com.peachfive.peachtalk.subscription.repository.SubscriptionRepository;
import com.peachfive.peachtalk.subscription.service.FakePaymentGateway;
import com.peachfive.peachtalk.subscription.service.FakePaymentGateway.NextCall;
import com.peachfive.peachtalk.subscription.service.FirstPaymentRecoveryService;
import com.peachfive.peachtalk.subscription.service.FirstPaymentRecoveryService.Outcome;
import com.peachfive.peachtalk.subscription.service.PaymentOrderService;
import com.peachfive.peachtalk.subscription.service.SubscriptionPeriods;
import com.peachfive.peachtalk.subscription.service.SubscriptionRenewalService;
import com.peachfive.peachtalk.subscription.service.SubscriptionStartService;
import com.peachfive.peachtalk.user.entity.Member;
import com.peachfive.peachtalk.user.repository.MemberRepository;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

// 첫 결제 결과 복구 (S15P31C109-233)
// READY 첫 결제 주문을 만들고 주문 시각을 과거로 옮긴 뒤 FirstPaymentRecoveryService.process로 한 건씩 처리해 결과를 본다
// "토스에서 승인됐지만 우리는 모름"은 가짜 연결부에 같은 주문번호로 직접 결제해 두는 것으로 흉내 낸다
// recoverStalePayments는 로컬 DB의 모든 오래된 READY 주문(수동 테스트로 남은 주문 포함)을 건드리므로 테스트에서 부르지 않는다
// 각 단계가 따로 커밋되는 흐름을 봐야 해서 @Transactional(롤백)을 쓰지 않고 끝나면 직접 지운다
@SpringBootTest
class FirstPaymentRecoveryTest {

    private static final int PRO_PRICE = 4900;
    private static final int OLD_MINUTES = 41;   // 복구 대상 (40분 지남)

    @Autowired private FirstPaymentRecoveryService recoveryService;
    @Autowired private SubscriptionRenewalService renewalService;
    @Autowired private PaymentOrderService paymentOrderService;
    @Autowired private SubscriptionStartService subscriptionStartService;
    // 실제 가짜 연결부를 감싼다. 조회 뒤에 오는 취소만 실패시킬 때 쓴다 (nextCall은 바로 다음 호출인 조회에 걸려서 안 된다)
    // 테스트마다 설정이 초기화된다
    @MockitoSpyBean private FakePaymentGateway fakeGateway;
    @Autowired private MemberRepository memberRepository;
    @Autowired private PaymentCustomerRepository paymentCustomerRepository;
    @Autowired private SubscriptionRepository subscriptionRepository;
    @Autowired private PaymentRepository paymentRepository;
    @Autowired private BillingKeyRepository billingKeyRepository;
    @Autowired private AutoRenewalRepository autoRenewalRepository;
    @Autowired private JdbcTemplate jdbcTemplate;

    private final List<Long> memberIds = new ArrayList<>();
    private Long memberId;
    private String customerKey;

    @BeforeEach
    void setUp() {
        fakeGateway.reset();
        memberId = givenMember();
        customerKey = paymentCustomerRepository.saveAndFlush(PaymentCustomer.issue(memberId)).getCustomerKey();
    }

    // 외래 키 순서대로 지운다 (이용 기간 → 결제 → 계약 → 카드 → customerKey → 회원)
    @AfterEach
    void cleanUp() {
        for (Long id : memberIds) {
            jdbcTemplate.update("DELETE FROM subscriptions WHERE member_id = ?", id);
            jdbcTemplate.update("DELETE FROM payments WHERE member_id = ?", id);
            jdbcTemplate.update("DELETE FROM auto_renewals WHERE member_id = ?", id);
            jdbcTemplate.update("DELETE FROM billing_keys WHERE member_id = ?", id);
            jdbcTemplate.update("DELETE FROM payment_customers WHERE member_id = ?", id);
            jdbcTemplate.update("DELETE FROM members WHERE id = ?", id);
        }
        fakeGateway.reset();
    }

    // ===== 도우미 =====

    private Long givenMember() {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        Long id = memberRepository.saveAndFlush(new Member("recover-" + suffix + "@example.com",
                "not-used", "rc" + suffix, LocalDate.of(2001, 3, 14), null)).getId();
        memberIds.add(id);
        subscriptionRepository.saveAndFlush(Subscription.free(id));
        return id;
    }

    // READY 첫 결제 주문 (주문 시각을 minutesAgo분 전으로)
    private Payment givenOrder(int minutesAgo) {
        Payment order = paymentRepository.saveAndFlush(new Payment(memberId,
                "ord_test_" + UUID.randomUUID().toString().replace("-", ""), FakePaymentGateway.PROVIDER_NAME,
                "PRO", PRO_PRICE));
        ageOrder(order, minutesAgo);
        return order;
    }

    private void ageOrder(Payment order, int minutesAgo) {
        jdbcTemplate.update("UPDATE payments SET created_at = now() - make_interval(mins => ?) WHERE id = ?",
                minutesAgo, order.getId());
    }

    // 토스에서는 이 주문이 승인된 상태를 만든다 (우리 DB는 READY 그대로)
    private ApprovedPayment approvedOnToss(Payment order) {
        return approvedOnToss(order, order.getAmount());
    }

    private ApprovedPayment approvedOnToss(Payment order, int amount) {
        IssuedCard issued = fakeGateway.issueBillingKey(customerKey, "test-auth-key");
        return fakeGateway.payWithBillingKey(new BillingPaymentRequest(issued.billingKey(), customerKey,
                order.getOrderId(), "피치톡 Pro 1개월", amount));
    }

    // 회원 저장 카드 (가짜 연결부 카드와 같은 카드사·번호)
    private BillingKey givenSavedCard() {
        IssuedCard issued = fakeGateway.issueBillingKey(customerKey, "test-auth-key");
        return billingKeyRepository.saveAndFlush(new BillingKey(memberId, issued.billingKey(),
                issued.cardCompany(), issued.cardMaskedNumber()));
    }

    // 다른 주문으로 이미 시작한 계약 (이중 결제 상황)
    private AutoRenewal givenLiveContract() {
        OffsetDateTime start = OffsetDateTime.now().truncatedTo(ChronoUnit.MICROS);
        return autoRenewalRepository.saveAndFlush(
                AutoRenewal.start(memberId, "PRO", givenSavedCard().getId(), start, start.plusMonths(1)));
    }

    private Payment reload(Payment payment) {
        return paymentRepository.findById(payment.getId()).orElseThrow();
    }

    private List<AutoRenewal> contracts() {
        return autoRenewalRepository.findAll().stream().filter(c -> c.isOwnedBy(memberId)).toList();
    }

    private int paidPeriodCount() {
        Integer n = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM subscriptions WHERE member_id = ? AND plan_code <> 'FREE'", Integer.class, memberId);
        return n == null ? 0 : n;
    }

    private PaymentLookup.Status tossStatus(Payment order) {
        return fakeGateway.findPaymentByOrderId(order.getOrderId()).orElseThrow().status();
    }

    // 승인 반영 후: 결제 APPROVED(계약 연결), 계약 1회차, 이용 기간 = 결제한 한국 날짜 0시부터 한 달
    private AutoRenewal assertRecovered(Payment order, ApprovedPayment approved) {
        Payment after = reload(order);
        assertThat(after.getStatus().name()).isEqualTo("APPROVED");
        assertThat(after.getProviderPaymentKey()).isEqualTo(approved.providerPaymentKey());
        assertThat(after.getCardCompany()).isEqualTo(FakePaymentGateway.CARD_COMPANY);

        List<AutoRenewal> contracts = contracts();
        assertThat(contracts).hasSize(1);
        AutoRenewal contract = contracts.get(0);
        assertThat(after.getAutoRenewalId()).isEqualTo(contract.getId());
        assertThat(contract.getCurrentPeriodNo()).isEqualTo(1);

        OffsetDateTime start = SubscriptionPeriods.startOfPaidDay(approved.approvedAt());
        Subscription period = subscriptionRepository.findAll().stream()
                .filter(s -> after.getId().equals(s.getPaymentId()))
                .findFirst().orElseThrow();
        assertThat(period.getStartedAt().toInstant()).isEqualTo(start.toInstant());
        assertThat(period.getExpiresAt().toInstant()).isEqualTo(SubscriptionPeriods.oneMonthAfter(start).toInstant());
        assertThat(contract.getCurrentPeriodEnd().toInstant()).isEqualTo(period.getExpiresAt().toInstant());
        return contract;
    }

    private void assertCanceled(Payment order, String reasonCode) {
        Payment after = reload(order);
        assertThat(after.getStatus().name()).isEqualTo("CANCELED");
        assertThat(after.getFailureCode()).isEqualTo(reasonCode);
        assertThat(after.getAutoRenewalId()).isNull();
        assertThat(tossStatus(order)).isEqualTo(PaymentLookup.Status.CANCELED);
    }

    // ===== 결제 안 한 주문·대상 시간 =====

    @Test
    void notPaidOrder_isFailed() {
        Payment order = givenOrder(OLD_MINUTES);

        assertThat(recoveryService.process(order.getId())).isEqualTo(Outcome.FAILED);

        Payment after = reload(order);
        assertThat(after.getStatus().name()).isEqualTo("FAILED");
        assertThat(after.getFailureCode()).isEqualTo("FIRST_PAYMENT_NOT_PAID");
        assertThat(contracts()).isEmpty();
    }

    @Test
    void orderYoungerThan40Minutes_isNotTouched() {
        Payment order = givenOrder(39);
        approvedOnToss(order);

        assertThat(recoveryService.process(order.getId())).isEqualTo(Outcome.SKIPPED);
        assertThat(reload(order).getStatus().name()).isEqualTo("READY");

        ageOrder(order, OLD_MINUTES);
        assertThat(recoveryService.process(order.getId())).isNotEqualTo(Outcome.SKIPPED);
    }

    @Test
    void declinedOnToss_isFailed() {
        Payment order = givenOrder(OLD_MINUTES);
        IssuedCard issued = fakeGateway.issueBillingKey(customerKey, "test-auth-key");
        fakeGateway.nextCall(NextCall.DECLINE);
        assertThatThrownBy(() -> fakeGateway.payWithBillingKey(new BillingPaymentRequest(issued.billingKey(),
                customerKey, order.getOrderId(), "피치톡 Pro 1개월", PRO_PRICE)));

        assertThat(recoveryService.process(order.getId())).isEqualTo(Outcome.FAILED);
        assertThat(reload(order).getFailureCode()).isEqualTo("LOOKUP_FAILED");
    }

    @Test
    void finishedOrder_andMissingPayment_areSkipped() {
        Payment finished = givenOrder(OLD_MINUTES);
        finished.fail("X", "x");
        paymentRepository.saveAndFlush(finished);

        assertThat(recoveryService.process(finished.getId())).isEqualTo(Outcome.SKIPPED);
        assertThat(recoveryService.process(-1L)).isEqualTo(Outcome.SKIPPED);
    }

    // ===== 승인 복구 =====

    @Test
    void approvedWithSavedCard_startsAutoRenewingContract() {
        BillingKey card = givenSavedCard();
        Payment order = givenOrder(OLD_MINUTES);
        ApprovedPayment approved = approvedOnToss(order);

        assertThat(recoveryService.process(order.getId())).isEqualTo(Outcome.RECOVERED);

        AutoRenewal contract = assertRecovered(order, approved);
        assertThat(contract.getStatus().name()).isEqualTo("ACTIVE");
        assertThat(contract.getBillingKeyId()).isEqualTo(card.getId());
        assertThat(paidPeriodCount()).isEqualTo(1);
    }

    @Test
    void approvedButCardRowLost_startsCancelScheduledContractWithoutCard() {
        // 새 카드로 결제한 직후 서버 저장이 실패해 카드 행까지 롤백된 상황 (회원 카드 없음)
        Payment order = givenOrder(OLD_MINUTES);
        ApprovedPayment approved = approvedOnToss(order);

        assertThat(recoveryService.process(order.getId())).isEqualTo(Outcome.RECOVERED_WITHOUT_CARD);

        AutoRenewal contract = assertRecovered(order, approved);
        assertThat(contract.getStatus().name()).isEqualTo("CANCEL_SCHEDULED");
        assertThat(contract.getBillingKeyId()).isNull();
        assertThat(contract.getCanceledAt()).isNotNull();
    }

    @Test
    void approvedWithTwoMatchingCards_doesNotGuess() {
        givenSavedCard();
        givenSavedCard();   // 같은 카드사·번호가 두 장 → 어느 빌링키인지 모른다
        Payment order = givenOrder(OLD_MINUTES);
        approvedOnToss(order);

        assertThat(recoveryService.process(order.getId())).isEqualTo(Outcome.RECOVERED_WITHOUT_CARD);
        assertThat(contracts().get(0).getBillingKeyId()).isNull();
    }

    @Test
    void cardlessContract_endsWithoutChargeAtPeriodEnd() {
        Payment order = givenOrder(OLD_MINUTES);
        approvedOnToss(order);
        recoveryService.process(order.getId());
        AutoRenewal contract = contracts().get(0);
        jdbcTemplate.update("UPDATE auto_renewals SET current_period_end = now() - interval '1 minute' WHERE id = ?",
                contract.getId());

        // 기간 끝: 해지 예약이라 자동 갱신이 결제 없이 끝낸다 (카드가 없어도 오류 없음)
        assertThat(renewalService.process(contract.getId())).isEqualTo(SubscriptionRenewalService.Outcome.EXPIRED);

        AutoRenewal ended = autoRenewalRepository.findById(contract.getId()).orElseThrow();
        assertThat(ended.getStatus().name()).isEqualTo("ENDED");
        assertThat(ended.getEndType().name()).isEqualTo("EXPIRED");
        assertThat(paidPeriodCount()).isEqualTo(1);
    }

    @Test
    void processTwice_recoversOnce() {
        Payment order = givenOrder(OLD_MINUTES);
        approvedOnToss(order);

        assertThat(recoveryService.process(order.getId())).isEqualTo(Outcome.RECOVERED_WITHOUT_CARD);
        assertThat(recoveryService.process(order.getId())).isEqualTo(Outcome.SKIPPED);

        assertThat(contracts()).hasSize(1);
        assertThat(paidPeriodCount()).isEqualTo(1);
    }

    @Test
    void approvedAmountDiffers_isNotApplied() {
        Payment order = givenOrder(OLD_MINUTES);
        approvedOnToss(order, PRO_PRICE + 100);

        assertThatThrownBy(() -> recoveryService.process(order.getId()))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("금액");
        assertThat(reload(order).getStatus().name()).isEqualTo("READY");
        assertThat(contracts()).isEmpty();
    }

    // ===== 구독 시작(SUB-4)에서 결과를 모른 주문 =====

    @Test
    void startSubscriptionGot502_thenRecoveryStartsSubscription() {
        BillingKey card = givenSavedCard();
        CreateOrderResponse created = paymentOrderService.createOrder(memberId, "PRO");
        fakeGateway.nextCall(NextCall.APPROVE_BUT_UNAVAILABLE);   // 토스는 승인, 앱은 502
        assertThatThrownBy(() -> subscriptionStartService.start(memberId,
                new StartSubscriptionRequest(created.orderId(), null, null, card.getId())))
                .isInstanceOf(PaymentGatewayUnavailableException.class);
        Payment order = paymentRepository.findByOrderId(created.orderId()).orElseThrow();
        assertThat(order.getStatus().name()).isEqualTo("READY");
        assertThat(contracts()).isEmpty();

        ageOrder(order, OLD_MINUTES);
        assertThat(recoveryService.process(order.getId())).isEqualTo(Outcome.RECOVERED);

        assertThat(reload(order).getStatus().name()).isEqualTo("APPROVED");
        assertThat(contracts().get(0).getBillingKeyId()).isEqualTo(card.getId());
    }

    // ===== 취소 =====

    @Test
    void duplicatePayment_isCanceledOnToss_andExistingContractUntouched() {
        AutoRenewal existing = givenLiveContract();
        Payment order = givenOrder(OLD_MINUTES);
        approvedOnToss(order);

        assertThat(recoveryService.process(order.getId())).isEqualTo(Outcome.CANCELED);

        assertCanceled(order, "DUPLICATE_CANCELED");
        assertThat(contracts()).hasSize(1);
        AutoRenewal after = autoRenewalRepository.findById(existing.getId()).orElseThrow();
        assertThat(after.getCurrentPeriodNo()).isEqualTo(1);
        assertThat(after.getCurrentPeriodEnd().toInstant()).isEqualTo(existing.getCurrentPeriodEnd().toInstant());
        assertThat(paidPeriodCount()).isZero();
    }

    @Test
    void withdrawnMember_paymentIsCanceled() {
        Payment order = givenOrder(OLD_MINUTES);
        approvedOnToss(order);
        jdbcTemplate.update("UPDATE members SET status = 'WITHDRAWN', withdrawn_at = now() WHERE id = ?", memberId);

        assertThat(recoveryService.process(order.getId())).isEqualTo(Outcome.CANCELED);

        assertCanceled(order, "UNUSABLE_MEMBER_CANCELED");
        assertThat(contracts()).isEmpty();
    }

    @Test
    void suspendedMember_paymentIsCanceled() {
        Payment order = givenOrder(OLD_MINUTES);
        approvedOnToss(order);
        jdbcTemplate.update("UPDATE members SET status = 'SUSPENDED' WHERE id = ?", memberId);

        assertThat(recoveryService.process(order.getId())).isEqualTo(Outcome.CANCELED);

        assertCanceled(order, "UNUSABLE_MEMBER_CANCELED");
        assertThat(contracts()).isEmpty();
    }

    @Test
    void cancelUnavailable_keepsReady_thenNextRunCancels() {
        givenLiveContract();
        Payment order = givenOrder(OLD_MINUTES);
        approvedOnToss(order);
        // 첫 취소만 통신 실패 (토스에는 아무것도 남지 않음), 다음부터는 정상
        doThrow(new PaymentGatewayUnavailableException()).doCallRealMethod()
                .when(fakeGateway).cancelPayment(any(), any(), any());

        assertThat(recoveryService.process(order.getId())).isEqualTo(Outcome.PENDING);
        assertThat(reload(order).getStatus().name()).isEqualTo("READY");
        assertThat(tossStatus(order)).isEqualTo(PaymentLookup.Status.APPROVED);

        assertThat(recoveryService.process(order.getId())).isEqualTo(Outcome.CANCELED);
        assertCanceled(order, "DUPLICATE_CANCELED");
    }

    @Test
    void cancelDoneButResponseLost_nextRunSeesCanceled_keepsReason() {
        givenLiveContract();
        Payment order = givenOrder(OLD_MINUTES);
        approvedOnToss(order);
        // 첫 취소: 토스는 취소했는데 응답을 못 받음
        doAnswer(invocation -> {
            invocation.callRealMethod();
            throw new PaymentGatewayUnavailableException();
        }).doCallRealMethod().when(fakeGateway).cancelPayment(any(), any(), any());

        assertThat(recoveryService.process(order.getId())).isEqualTo(Outcome.PENDING);
        assertThat(reload(order).getStatus().name()).isEqualTo("READY");
        assertThat(tossStatus(order)).isEqualTo(PaymentLookup.Status.CANCELED);

        // 다음 실행: 조회로 취소를 확인하고, 지금도 보이는 이유(이중 결제)로 기록한다
        assertThat(recoveryService.process(order.getId())).isEqualTo(Outcome.CANCELED);
        assertCanceled(order, "DUPLICATE_CANCELED");
    }

    @Test
    void cancelRejected_keepsReady() {
        givenLiveContract();
        Payment order = givenOrder(OLD_MINUTES);
        approvedOnToss(order);
        doThrow(new PaymentCancelRejectedException("NOT_CANCELABLE_PAYMENT", "[테스트] 취소할 수 없는 결제"))
                .when(fakeGateway).cancelPayment(any(), any(), any());

        assertThat(recoveryService.process(order.getId())).isEqualTo(Outcome.CANCEL_REJECTED);

        assertThat(reload(order).getStatus().name()).isEqualTo("READY");
        assertThat(tossStatus(order)).isEqualTo(PaymentLookup.Status.APPROVED);
    }

    // ===== 조회 실패 =====

    @Test
    void lookupUnavailable_keepsReady() {
        Payment order = givenOrder(OLD_MINUTES);
        approvedOnToss(order);
        fakeGateway.nextCall(NextCall.UNAVAILABLE);

        assertThat(recoveryService.process(order.getId())).isEqualTo(Outcome.PENDING);

        assertThat(reload(order).getStatus().name()).isEqualTo("READY");
        assertThat(contracts()).isEmpty();
    }
}
