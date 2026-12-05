package com.peachfive.peachtalk.subscription;

import static org.assertj.core.api.Assertions.assertThat;

import com.peachfive.peachtalk.subscription.dto.ApprovedPayment;
import com.peachfive.peachtalk.subscription.dto.BillingPaymentRequest;
import com.peachfive.peachtalk.subscription.dto.IssuedCard;
import com.peachfive.peachtalk.subscription.entity.AutoRenewal;
import com.peachfive.peachtalk.subscription.entity.BillingKey;
import com.peachfive.peachtalk.subscription.entity.Payment;
import com.peachfive.peachtalk.subscription.entity.PaymentCustomer;
import com.peachfive.peachtalk.subscription.entity.PaymentRefund;
import com.peachfive.peachtalk.subscription.entity.PaymentRefundStatus;
import com.peachfive.peachtalk.subscription.entity.Subscription;
import com.peachfive.peachtalk.subscription.repository.AutoRenewalRepository;
import com.peachfive.peachtalk.subscription.repository.BillingKeyRepository;
import com.peachfive.peachtalk.subscription.repository.PaymentCustomerRepository;
import com.peachfive.peachtalk.subscription.repository.PaymentRefundRepository;
import com.peachfive.peachtalk.subscription.repository.PaymentRepository;
import com.peachfive.peachtalk.subscription.repository.SubscriptionRepository;
import com.peachfive.peachtalk.subscription.service.FakePaymentGateway;
import com.peachfive.peachtalk.subscription.service.FakePaymentGateway.NextCall;
import com.peachfive.peachtalk.subscription.service.RefundRecoveryService;
import com.peachfive.peachtalk.subscription.service.RefundRecoveryService.Outcome;
import com.peachfive.peachtalk.user.entity.Member;
import com.peachfive.peachtalk.user.repository.MemberRepository;
import java.time.Duration;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;

// 처리 중으로 남은 환불 복구 (S15P31C109-386): 가짜 결제 채널 결과별로 환불 상태가 어떻게 바뀌는지 확인한다
// 처리기가 결과를 새 트랜잭션으로 커밋하므로 @Transactional(롤백)을 쓰지 않고 끝나면 직접 지운다
// recoverStaleRefunds는 로컬 DB의 모든 오래된 REQUESTED(수동 테스트로 남은 것 포함)를 건드리므로 부르지 않고 process만 부른다
// 기본 설정값: min-age 10분, give-up-after 14일
@SpringBootTest
class RefundRecoveryTest {

    private static final int PRO_PRICE = 4900;
    private static final int REFUND_AMOUNT = 3103;

    @Autowired private RefundRecoveryService recoveryService;
    @Autowired private FakePaymentGateway fakeGateway;
    @Autowired private MemberRepository memberRepository;
    @Autowired private PaymentCustomerRepository paymentCustomerRepository;
    @Autowired private SubscriptionRepository subscriptionRepository;
    @Autowired private PaymentRepository paymentRepository;
    @Autowired private BillingKeyRepository billingKeyRepository;
    @Autowired private AutoRenewalRepository autoRenewalRepository;
    @Autowired private PaymentRefundRepository paymentRefundRepository;
    @Autowired private JdbcTemplate jdbcTemplate;

    private Member member;
    private PaymentCustomer customer;

    @BeforeEach
    void setUp() {
        fakeGateway.reset();
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        member = memberRepository.saveAndFlush(new Member("refund-recovery-" + suffix + "@example.com", "hashed",
                "r" + suffix, LocalDate.of(2001, 3, 14), null));
        subscriptionRepository.saveAndFlush(Subscription.free(member.getId()));
        customer = paymentCustomerRepository.saveAndFlush(PaymentCustomer.issue(member.getId()));
    }

    // 외래 키 순서대로 지운다 (환불 → 이용 기간 → 결제 → 계약 → 카드 → customerKey → 회원)
    @AfterEach
    void cleanUp() {
        Long id = member.getId();
        jdbcTemplate.update("DELETE FROM payment_refunds WHERE member_id = ?", id);
        jdbcTemplate.update("DELETE FROM subscriptions WHERE member_id = ?", id);
        jdbcTemplate.update("DELETE FROM payments WHERE member_id = ?", id);
        jdbcTemplate.update("DELETE FROM auto_renewals WHERE member_id = ?", id);
        jdbcTemplate.update("DELETE FROM billing_keys WHERE member_id = ?", id);
        jdbcTemplate.update("DELETE FROM payment_customers WHERE member_id = ?", id);
        jdbcTemplate.update("DELETE FROM members WHERE id = ?", id);
        fakeGateway.reset();
    }

    // ===== 도우미 =====

    // 가짜 채널에서 실제로 결제한 Pro 계약을 즉시 해지했고, 환불 요청이 requestedAt에 REQUESTED로 남은 상태
    // (즉시 해지 2단계에서 토스 응답을 못 받은 경우와 같다)
    private PaymentRefund requestedRefund(OffsetDateTime requestedAt) {
        IssuedCard issued = fakeGateway.issueBillingKey(customer.getCustomerKey(), "auth_test");
        BillingKey card = billingKeyRepository.saveAndFlush(new BillingKey(member.getId(), issued.billingKey(),
                issued.cardCompany(), issued.cardMaskedNumber()));
        String orderId = "ord_" + UUID.randomUUID().toString().replace("-", "");
        ApprovedPayment approved = fakeGateway.payWithBillingKey(new BillingPaymentRequest(issued.billingKey(),
                customer.getCustomerKey(), orderId, "피치톡 Pro 1개월", PRO_PRICE));

        OffsetDateTime start = requestedAt.minusDays(10);
        AutoRenewal contract = autoRenewalRepository.saveAndFlush(
                AutoRenewal.start(member.getId(), "PRO", card.getId(), start, start.plusMonths(1)));
        Payment payment = paymentRepository.saveAndFlush(new Payment(member.getId(), orderId,
                FakePaymentGateway.PROVIDER_NAME, "PRO", PRO_PRICE));
        payment.approve(approved.providerPaymentKey(), start, contract.getId(),
                approved.cardCompany(), approved.cardMaskedNumber());
        paymentRepository.saveAndFlush(payment);
        return paymentRefundRepository.saveAndFlush(PaymentRefund.request(payment.getId(), member.getId(),
                contract.getId(), REFUND_AMOUNT, 19, 30, start.plusMonths(1), requestedAt));
    }

    private PaymentRefund reload(PaymentRefund refund) {
        return paymentRefundRepository.findById(refund.getId()).orElseThrow();
    }

    private String paymentKeyOf(PaymentRefund refund) {
        return paymentRepository.findById(refund.getPaymentId()).orElseThrow().getProviderPaymentKey();
    }

    private static OffsetDateTime ago(Duration duration) {
        return OffsetDateTime.now().minus(duration);
    }

    // ===== 완료 기준: 토스 성공·거절·계속 응답 없음 =====

    @Test
    void tossSucceeds_refundBecomesDone() {
        PaymentRefund refund = requestedRefund(ago(Duration.ofMinutes(30)));

        assertThat(recoveryService.process(refund.getId())).isEqualTo(Outcome.DONE);

        PaymentRefund found = reload(refund);
        assertThat(found.getStatus()).isEqualTo(PaymentRefundStatus.DONE);
        assertThat(found.getProviderTransactionKey()).startsWith("fake_tx_");
        assertThat(found.getCompletedAt()).isNotNull();
        assertThat(fakeGateway.canceledAmount(paymentKeyOf(refund))).isEqualTo(REFUND_AMOUNT);
    }

    @Test
    void tossRejects_refundBecomesFailed() {
        PaymentRefund refund = requestedRefund(ago(Duration.ofMinutes(30)));
        fakeGateway.nextCall(NextCall.DECLINE);

        assertThat(recoveryService.process(refund.getId())).isEqualTo(Outcome.FAILED);

        PaymentRefund found = reload(refund);
        assertThat(found.getStatus()).isEqualTo(PaymentRefundStatus.FAILED);
        assertThat(found.getFailureCode()).isEqualTo("NOT_CANCELABLE_PAYMENT");
        assertThat(fakeGateway.canceledAmount(paymentKeyOf(refund))).isZero();
    }

    @Test
    void tossStillUnavailable_staysRequested_andNextRunCompletes() {
        PaymentRefund refund = requestedRefund(ago(Duration.ofMinutes(30)));
        fakeGateway.nextCall(NextCall.UNAVAILABLE);

        assertThat(recoveryService.process(refund.getId())).isEqualTo(Outcome.PENDING);
        assertThat(reload(refund).getStatus()).isEqualTo(PaymentRefundStatus.REQUESTED);
        assertThat(reload(refund).getCompletedAt()).isNull();

        // 다음 실행: 토스가 살아나면 완료
        assertThat(recoveryService.process(refund.getId())).isEqualTo(Outcome.DONE);
        assertThat(reload(refund).getStatus()).isEqualTo(PaymentRefundStatus.DONE);
    }

    @Test
    void tossRefundedButResponseLost_retryWithSameKey_refundsOnce() {
        PaymentRefund refund = requestedRefund(ago(Duration.ofMinutes(30)));
        // 토스에서는 취소됐지만 응답을 못 받음
        fakeGateway.nextCall(NextCall.APPROVE_BUT_UNAVAILABLE);
        assertThat(recoveryService.process(refund.getId())).isEqualTo(Outcome.PENDING);

        assertThat(recoveryService.process(refund.getId())).isEqualTo(Outcome.DONE);

        // 같은 멱등키라 두 번 취소되지 않는다
        assertThat(fakeGateway.canceledAmount(paymentKeyOf(refund))).isEqualTo(REFUND_AMOUNT);
    }

    // ===== 포기 (give-up-after 14일) =====

    @Test
    void requestedLongerThanGiveUpAfter_failsAsUnconfirmed_withoutCallingToss() {
        PaymentRefund refund = requestedRefund(ago(Duration.ofDays(14).plusMinutes(1)));

        assertThat(recoveryService.process(refund.getId())).isEqualTo(Outcome.GAVE_UP);

        PaymentRefund found = reload(refund);
        assertThat(found.getStatus()).isEqualTo(PaymentRefundStatus.FAILED);
        assertThat(found.getFailureCode()).isEqualTo(RefundRecoveryService.UNCONFIRMED_CODE);
        assertThat(found.getCompletedAt()).isNotNull();
        // 멱등키가 만료됐을 수 있어 토스를 부르지 않는다
        assertThat(fakeGateway.canceledAmount(paymentKeyOf(refund))).isZero();
    }

    @Test
    void requestedJustUnderGiveUpAfter_isStillRetried() {
        PaymentRefund refund = requestedRefund(ago(Duration.ofDays(14).minusHours(1)));

        assertThat(recoveryService.process(refund.getId())).isEqualTo(Outcome.DONE);
    }

    // ===== 처리하지 않는 경우 =====

    @Test
    void requestedWithinMinAge_isSkipped() {
        // 즉시 해지 요청이 아직 토스 응답을 기다리는 중일 수 있다
        PaymentRefund refund = requestedRefund(ago(Duration.ofMinutes(1)));

        assertThat(recoveryService.process(refund.getId())).isEqualTo(Outcome.SKIPPED);

        assertThat(reload(refund).getStatus()).isEqualTo(PaymentRefundStatus.REQUESTED);
        assertThat(fakeGateway.canceledAmount(paymentKeyOf(refund))).isZero();
    }

    @Test
    void alreadyFinishedOrMissing_isSkipped() {
        PaymentRefund refund = requestedRefund(ago(Duration.ofMinutes(30)));
        assertThat(recoveryService.process(refund.getId())).isEqualTo(Outcome.DONE);

        // 이미 DONE이면 다시 요청하지 않는다
        assertThat(recoveryService.process(refund.getId())).isEqualTo(Outcome.SKIPPED);
        assertThat(recoveryService.process(-1L)).isEqualTo(Outcome.SKIPPED);
        assertThat(fakeGateway.canceledAmount(paymentKeyOf(refund))).isEqualTo(REFUND_AMOUNT);
    }
}
