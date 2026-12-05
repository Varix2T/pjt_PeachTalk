package com.peachfive.peachtalk.subscription;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.peachfive.peachtalk.subscription.entity.AutoRenewal;
import com.peachfive.peachtalk.subscription.entity.AutoRenewalEndType;
import com.peachfive.peachtalk.subscription.entity.BillingKey;
import com.peachfive.peachtalk.subscription.entity.Payment;
import com.peachfive.peachtalk.subscription.entity.PaymentRefund;
import com.peachfive.peachtalk.subscription.entity.PaymentRefundStatus;
import com.peachfive.peachtalk.subscription.entity.PaymentStatus;
import com.peachfive.peachtalk.subscription.entity.Subscription;
import com.peachfive.peachtalk.subscription.repository.AutoRenewalRepository;
import com.peachfive.peachtalk.subscription.repository.BillingKeyRepository;
import com.peachfive.peachtalk.subscription.repository.PaymentRefundRepository;
import com.peachfive.peachtalk.subscription.repository.PaymentRepository;
import com.peachfive.peachtalk.subscription.repository.SubscriptionRepository;
import com.peachfive.peachtalk.user.entity.Member;
import com.peachfive.peachtalk.user.repository.MemberRepository;
import jakarta.persistence.EntityManager;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.PageRequest;
import org.springframework.transaction.annotation.Transactional;

// 로컬 DB(V21 적용)에 붙여서 환불 매핑·V21 제약·즉시 해지 저장(S15P31C109-385)과 복구 대상 조회(386)를 확인한다
// @Transactional: 테스트마다 끝나면 롤백하므로 DB에 데이터가 남지 않는다
@SpringBootTest
@Transactional
class PaymentRefundRepositoryTest {

    // DB 저장 정밀도(마이크로초)에 맞춘 시각
    private static final OffsetDateTime NOW =
            OffsetDateTime.now(ZoneOffset.UTC).truncatedTo(ChronoUnit.MICROS);

    @Autowired private MemberRepository memberRepository;
    @Autowired private BillingKeyRepository billingKeyRepository;
    @Autowired private AutoRenewalRepository autoRenewalRepository;
    @Autowired private PaymentRepository paymentRepository;
    @Autowired private SubscriptionRepository subscriptionRepository;
    @Autowired private PaymentRefundRepository paymentRefundRepository;
    @Autowired private EntityManager entityManager;

    private Long newMemberId() {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        Member member = new Member("test-" + suffix + "@example.com", "hashed-password",
                "t" + suffix, LocalDate.of(2001, 3, 14), null);
        return memberRepository.saveAndFlush(member).getId();
    }

    private AutoRenewal newContract(Long memberId) {
        Long cardId = billingKeyRepository.saveAndFlush(
                new BillingKey(memberId, "test-billing-key-" + UUID.randomUUID(), "신한", "53651011****333*")).getId();
        return autoRenewalRepository.saveAndFlush(
                AutoRenewal.start(memberId, "PRO", cardId, NOW.minusDays(10), NOW.minusDays(10).plusMonths(1)));
    }

    private Payment approvedPayment(Long memberId, Long contractId) {
        Payment payment = paymentRepository.saveAndFlush(
                new Payment(memberId, "order-" + UUID.randomUUID(), "TOSS", "PRO", 4900));
        payment.approve("pk-" + UUID.randomUUID(), NOW.minusDays(10), contractId, "신한", "53651011****333*");
        return paymentRepository.saveAndFlush(payment);
    }

    private PaymentRefund newRefund(Long memberId, Long contractId, Long paymentId) {
        return PaymentRefund.request(paymentId, memberId, contractId, 3103, 19, 30, NOW.plusDays(20), NOW);
    }

    private void flushAndClear() {
        entityManager.flush();
        entityManager.clear();
    }

    @Test
    void refund_isSaved_completed_andLoaded() {
        Long memberId = newMemberId();
        AutoRenewal contract = newContract(memberId);
        Payment payment = approvedPayment(memberId, contract.getId());
        PaymentRefund saved = paymentRefundRepository.saveAndFlush(newRefund(memberId, contract.getId(), payment.getId()));

        saved.complete("tx_refund_1", NOW.plusSeconds(2));
        paymentRefundRepository.saveAndFlush(saved);
        flushAndClear();

        PaymentRefund found = paymentRefundRepository.findByPaymentId(payment.getId()).orElseThrow();
        assertThat(found.getStatus()).isEqualTo(PaymentRefundStatus.DONE);
        assertThat(found.getAmount()).isEqualTo(3103);
        assertThat(found.getRemainingDays()).isEqualTo(19);
        assertThat(found.getTotalDays()).isEqualTo(30);
        assertThat(found.getPeriodEnd().toInstant()).isEqualTo(NOW.plusDays(20).toInstant());
        assertThat(found.getIdempotencyKey()).isEqualTo(saved.getIdempotencyKey());
        assertThat(found.getProviderTransactionKey()).isEqualTo("tx_refund_1");
        assertThat(found.getCompletedAt().toInstant()).isEqualTo(NOW.plusSeconds(2).toInstant());
        // 부분 환불해도 결제는 승인 상태 그대로다
        assertThat(paymentRepository.findById(payment.getId()).orElseThrow().getStatus())
                .isEqualTo(PaymentStatus.APPROVED);
    }

    @Test
    void findByPaymentIdIn_returnsRefundsOfGivenPayments() {
        Long memberId = newMemberId();
        AutoRenewal contract = newContract(memberId);
        Payment refunded = approvedPayment(memberId, contract.getId());
        // 같은 계약·회차에는 승인 결제가 하나뿐이라(ux_payments_renewal_period) 두 번째는 2회차 갱신 결제로 만든다
        Payment notRefunded = paymentRepository.saveAndFlush(Payment.renewal(memberId, "renew-" + UUID.randomUUID(),
                "TOSS", "PRO", 4900, contract.getId(), 2, NOW));
        notRefunded.approve("pk-" + UUID.randomUUID(), NOW, contract.getId(), "신한", "53651011****333*");
        paymentRepository.saveAndFlush(notRefunded);
        paymentRefundRepository.saveAndFlush(newRefund(memberId, contract.getId(), refunded.getId()));

        List<PaymentRefund> found = paymentRefundRepository.findByPaymentIdIn(List.of(refunded.getId(), notRefunded.getId()));

        assertThat(found).extracting(PaymentRefund::getPaymentId).containsExactly(refunded.getId());
    }

    @Test
    void secondRefund_forSamePayment_fails() {
        Long memberId = newMemberId();
        AutoRenewal contract = newContract(memberId);
        Payment payment = approvedPayment(memberId, contract.getId());
        paymentRefundRepository.saveAndFlush(newRefund(memberId, contract.getId(), payment.getId()));

        // 결제 하나에 환불은 한 번 (ux_payment_refunds_payment)
        assertThatThrownBy(() -> paymentRefundRepository.saveAndFlush(newRefund(memberId, contract.getId(), payment.getId())))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void doneWithoutTransactionKey_isRejectedByDb() {
        Long memberId = newMemberId();
        AutoRenewal contract = newContract(memberId);
        PaymentRefund saved = paymentRefundRepository.saveAndFlush(
                newRefund(memberId, contract.getId(), approvedPayment(memberId, contract.getId()).getId()));

        assertThatThrownBy(() -> {
            entityManager.createNativeQuery(
                            "UPDATE payment_refunds SET status = 'DONE', completed_at = now() WHERE id = :id")
                    .setParameter("id", saved.getId())
                    .executeUpdate();
            entityManager.flush();
        }).rootCause().hasMessageContaining("ck_payment_refunds_done");
    }

    @Test
    void requestedWithCompletedAt_isRejectedByDb() {
        Long memberId = newMemberId();
        AutoRenewal contract = newContract(memberId);
        PaymentRefund saved = paymentRefundRepository.saveAndFlush(
                newRefund(memberId, contract.getId(), approvedPayment(memberId, contract.getId()).getId()));

        assertThatThrownBy(() -> {
            entityManager.createNativeQuery("UPDATE payment_refunds SET completed_at = now() WHERE id = :id")
                    .setParameter("id", saved.getId())
                    .executeUpdate();
            entityManager.flush();
        }).rootCause().hasMessageContaining("ck_payment_refunds_complete");
    }

    // ── 복구 대상 조회 (S15P31C109-386) ──
    // 로컬 DB는 다른 테스트·앱이 같이 쓰므로, 아주 오래된 시각(ANCIENT)에 요청한 환불만 만들어 그 범위로만 조회한다

    private static final OffsetDateTime ANCIENT = NOW.minusYears(30);

    // 회원·계약·결제를 새로 만들어 requestedAt 시각의 REQUESTED 환불을 저장한다 (결제 하나에 환불 하나)
    private PaymentRefund savedRefundRequestedAt(OffsetDateTime requestedAt) {
        Long memberId = newMemberId();
        AutoRenewal contract = newContract(memberId);
        Payment payment = approvedPayment(memberId, contract.getId());
        return paymentRefundRepository.saveAndFlush(PaymentRefund.request(payment.getId(), memberId, contract.getId(),
                3103, 19, 30, NOW.plusDays(20), requestedAt));
    }

    @Test
    void findStaleRequestedIds_returnsOnlyRequestedBeforeCutoff_oldestFirst() {
        PaymentRefund newer = savedRefundRequestedAt(ANCIENT.plusMinutes(2));
        PaymentRefund older = savedRefundRequestedAt(ANCIENT.plusMinutes(1));
        PaymentRefund notYet = savedRefundRequestedAt(ANCIENT.plusMinutes(20));   // cutoff 뒤
        PaymentRefund done = savedRefundRequestedAt(ANCIENT.plusMinutes(3));
        done.complete("tx_done", ANCIENT.plusMinutes(4));
        PaymentRefund failed = savedRefundRequestedAt(ANCIENT.plusMinutes(3));
        failed.fail("NOT_CANCELABLE_PAYMENT", "취소할 수 없는 결제", ANCIENT.plusMinutes(4));
        flushAndClear();

        List<Long> ids = paymentRefundRepository.findStaleRequestedIds(ANCIENT.plusMinutes(10), PageRequest.of(0, 50));

        // 결과를 아는 DONE·FAILED와 cutoff 뒤에 요청한 건은 빠진다
        assertThat(ids).containsExactly(older.getId(), newer.getId());
        assertThat(ids).doesNotContain(notYet.getId(), done.getId(), failed.getId());
    }

    @Test
    void findStaleRequestedIds_readsAtMostPageSize() {
        PaymentRefund first = savedRefundRequestedAt(ANCIENT.plusMinutes(1));
        PaymentRefund second = savedRefundRequestedAt(ANCIENT.plusMinutes(2));
        savedRefundRequestedAt(ANCIENT.plusMinutes(3));

        List<Long> ids = paymentRefundRepository.findStaleRequestedIds(ANCIENT.plusMinutes(10), PageRequest.of(0, 2));

        // 가장 오래된 2건만. 나머지는 다음 실행에서 처리한다
        assertThat(ids).containsExactly(first.getId(), second.getId());
    }

    @Test
    void findByIdForUpdate_loadsRefund() {
        PaymentRefund saved = savedRefundRequestedAt(NOW);
        flushAndClear();

        assertThat(paymentRefundRepository.findByIdForUpdate(saved.getId()))
                .get().extracting(PaymentRefund::getStatus).isEqualTo(PaymentRefundStatus.REQUESTED);
        assertThat(paymentRefundRepository.findByIdForUpdate(-1L)).isEmpty();
    }

    // ── 즉시 해지로 바뀌는 다른 테이블 (V21) ──

    @Test
    void terminatedContract_isSaved_andNextContractIsAllowed() {
        Long memberId = newMemberId();
        AutoRenewal contract = newContract(memberId);

        contract.end(AutoRenewalEndType.TERMINATED, NOW);
        autoRenewalRepository.saveAndFlush(contract);
        flushAndClear();

        AutoRenewal found = autoRenewalRepository.findById(contract.getId()).orElseThrow();
        assertThat(found.getEndType()).isEqualTo(AutoRenewalEndType.TERMINATED);
        assertThat(autoRenewalRepository.findLiveByMemberId(memberId)).isEmpty();
        // 끝난 계약이므로 바로 새 계약(다른 플랜)을 시작할 수 있다
        assertThat(newContract(memberId).getId()).isNotEqualTo(contract.getId());
    }

    @Test
    void endNowSubscription_isNoLongerCurrentPaidPlan() {
        Long memberId = newMemberId();
        AutoRenewal contract = newContract(memberId);
        Payment payment = approvedPayment(memberId, contract.getId());
        Subscription period = subscriptionRepository.saveAndFlush(
                Subscription.paid(memberId, "PRO", payment.getId(), NOW.minusDays(10), NOW.plusDays(20)));

        period.endNow(NOW);
        subscriptionRepository.saveAndFlush(period);
        flushAndClear();

        // 현재 플랜 판정(만료 전 유료 구독)에서 빠진다 → FREE
        assertThat(subscriptionRepository.findFirstByMemberIdAndPlanCodeNotAndExpiresAtAfterOrderByExpiresAtDesc(
                memberId, Subscription.FREE_PLAN_CODE, NOW)).isEmpty();
    }
}
