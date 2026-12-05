package com.peachfive.peachtalk.subscription;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.peachfive.peachtalk.subscription.entity.AutoRenewal;
import com.peachfive.peachtalk.subscription.entity.BillingKey;
import com.peachfive.peachtalk.subscription.entity.Payment;
import com.peachfive.peachtalk.subscription.entity.PaymentStatus;
import com.peachfive.peachtalk.subscription.repository.AutoRenewalRepository;
import com.peachfive.peachtalk.subscription.repository.BillingKeyRepository;
import com.peachfive.peachtalk.subscription.repository.PaymentRepository;
import com.peachfive.peachtalk.user.entity.Member;
import com.peachfive.peachtalk.user.repository.MemberRepository;
import jakarta.persistence.EntityManager;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.transaction.annotation.Transactional;

// 로컬 DB(V6 적용)에 붙여서 결제의 계약·회차·카드 정보 매핑과 V6 제약을 확인한다
// @Transactional: 테스트마다 끝나면 롤백하므로 DB에 데이터가 남지 않는다
@SpringBootTest
@Transactional
class PaymentBillingRepositoryTest {

    private static final OffsetDateTime NOW =
            OffsetDateTime.now(ZoneOffset.UTC).truncatedTo(ChronoUnit.MICROS);

    @Autowired private MemberRepository memberRepository;
    @Autowired private BillingKeyRepository billingKeyRepository;
    @Autowired private AutoRenewalRepository autoRenewalRepository;
    @Autowired private PaymentRepository paymentRepository;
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
                AutoRenewal.start(memberId, "PRO", cardId, NOW, NOW.plusMonths(1)));
    }

    private static String orderId() {
        return "order-" + UUID.randomUUID();
    }

    private Payment renewal(Long memberId, Long contractId, int periodNo) {
        return Payment.renewal(memberId, "renew-" + UUID.randomUUID(), "TOSS", "PRO", 4900, contractId, periodNo, NOW);
    }

    @Test
    void firstPayment_approved_isSavedWithContractAndCard() {
        Long memberId = newMemberId();
        AutoRenewal contract = newContract(memberId);
        Payment payment = paymentRepository.saveAndFlush(new Payment(memberId, orderId(), "TOSS", "PRO", 4900));

        payment.approve("pk-" + UUID.randomUUID(), NOW, contract.getId(), "신한", "53651011****333*");
        paymentRepository.saveAndFlush(payment);
        entityManager.clear();

        Payment found = paymentRepository.findById(payment.getId()).orElseThrow();
        assertThat(found.getStatus()).isEqualTo(PaymentStatus.APPROVED);
        assertThat(found.getPeriodNo()).isEqualTo(1);
        assertThat(found.getAutoRenewalId()).isEqualTo(contract.getId());
        assertThat(found.getCardCompany()).isEqualTo("신한");
        assertThat(found.getCardMaskedNumber()).isEqualTo("53651011****333*");
    }

    @Test
    void failedPayment_isSavedWithReason() {
        Payment payment = paymentRepository.saveAndFlush(new Payment(newMemberId(), orderId(), "TOSS", "PRO", 4900));

        payment.fail("REJECT_CARD_COMPANY", "카드사에서 거절했습니다.");
        paymentRepository.saveAndFlush(payment);
        entityManager.clear();

        Payment found = paymentRepository.findById(payment.getId()).orElseThrow();
        assertThat(found.getStatus()).isEqualTo(PaymentStatus.FAILED);
        assertThat(found.getFailureCode()).isEqualTo("REJECT_CARD_COMPANY");
        assertThat(found.getAutoRenewalId()).isNull();
    }

    // ── 첫 결제 복구 (V12, S15P31C109-233) ──

    @Test
    void canceledFirstPayment_isSaved_withoutContract() {
        Payment payment = paymentRepository.saveAndFlush(new Payment(newMemberId(), orderId(), "TOSS", "PRO", 4900));

        payment.cancel("pk-" + UUID.randomUUID(), NOW, "신한", "53651011****333*", "DUPLICATE_CANCELED", "중복 결제 자동 취소");
        paymentRepository.saveAndFlush(payment);
        entityManager.clear();

        Payment found = paymentRepository.findById(payment.getId()).orElseThrow();
        assertThat(found.getStatus()).isEqualTo(PaymentStatus.CANCELED);
        assertThat(found.getFailureCode()).isEqualTo("DUPLICATE_CANCELED");
        assertThat(found.getProviderPaymentKey()).isNotNull();
        assertThat(found.getAutoRenewalId()).isNull();
    }

    @Test
    void findStaleFirstPaymentIds_returnsOnlyOldReadyFirstPayments() {
        Long memberId = newMemberId();
        AutoRenewal contract = newContract(memberId);
        Payment oldReady = paymentRepository.saveAndFlush(new Payment(memberId, orderId(), "TOSS", "PRO", 4900));
        Payment newReady = paymentRepository.saveAndFlush(new Payment(memberId, orderId(), "TOSS", "PRO", 4900));
        Payment oldFailed = paymentRepository.saveAndFlush(new Payment(memberId, orderId(), "TOSS", "PRO", 4900));
        oldFailed.fail("X", "x");
        paymentRepository.saveAndFlush(oldFailed);
        Payment oldRenewal = paymentRepository.saveAndFlush(renewal(memberId, contract.getId(), 2));
        OffsetDateTime cutoff = NOW.minusMinutes(40);
        for (Payment old : new Payment[] {oldReady, oldFailed, oldRenewal}) {
            entityManager.createNativeQuery("UPDATE payments SET created_at = :at WHERE id = :id")
                    .setParameter("at", cutoff.minusMinutes(1))
                    .setParameter("id", old.getId())
                    .executeUpdate();
        }
        entityManager.createNativeQuery("UPDATE payments SET created_at = :at WHERE id = :id")
                .setParameter("at", cutoff.plusMinutes(1))
                .setParameter("id", newReady.getId())
                .executeUpdate();

        assertThat(paymentRepository.findStaleFirstPaymentIds(cutoff))
                .contains(oldReady.getId())
                .doesNotContain(newReady.getId(), oldFailed.getId(), oldRenewal.getId());
    }

    @Test
    void renewalPayment_isSaved() {
        Long memberId = newMemberId();
        AutoRenewal contract = newContract(memberId);

        Payment saved = paymentRepository.saveAndFlush(renewal(memberId, contract.getId(), 2));
        entityManager.clear();

        Payment found = paymentRepository.findById(saved.getId()).orElseThrow();
        assertThat(found.getAutoRenewalId()).isEqualTo(contract.getId());
        assertThat(found.getPeriodNo()).isEqualTo(2);
        assertThat(found.getStatus()).isEqualTo(PaymentStatus.READY);
    }

    @Test
    void sameContractAndPeriod_secondReady_fails() {
        Long memberId = newMemberId();
        AutoRenewal contract = newContract(memberId);
        paymentRepository.saveAndFlush(renewal(memberId, contract.getId(), 2));

        // 같은 계약·회차에 READY·APPROVED는 하나만 (ux_payments_renewal_period) → 중복 갱신 결제 방지
        assertThatThrownBy(() -> paymentRepository.saveAndFlush(renewal(memberId, contract.getId(), 2)))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void sameContractAndPeriod_retryAllowed_afterFailed() {
        Long memberId = newMemberId();
        AutoRenewal contract = newContract(memberId);
        Payment first = paymentRepository.saveAndFlush(renewal(memberId, contract.getId(), 2));
        first.fail("NETWORK", "결과 확인 후 결제 기록 없음");
        paymentRepository.saveAndFlush(first);

        Payment retry = paymentRepository.saveAndFlush(renewal(memberId, contract.getId(), 2));

        assertThat(retry.getId()).isNotEqualTo(first.getId());
    }
}
