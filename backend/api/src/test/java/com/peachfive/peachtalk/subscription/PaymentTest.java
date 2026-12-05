package com.peachfive.peachtalk.subscription;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.peachfive.peachtalk.subscription.entity.Payment;
import com.peachfive.peachtalk.subscription.entity.PaymentStatus;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;

// 결제 승인·실패 규칙 (스프링·DB 없이 단위 테스트)
class PaymentTest {

    private static final OffsetDateTime NOW = OffsetDateTime.of(2026, 11, 1, 10, 0, 0, 0, ZoneOffset.ofHours(9));

    private static Payment firstOrder() {
        return new Payment(1L, "order-1", "TOSS", "PRO", 4900);
    }

    private static Payment renewalOrder() {
        return Payment.renewal(1L, "renew-7-2-1", "TOSS", "PRO", 4900, 7L, 2, NOW);
    }

    @Test
    void firstOrder_isReady_period1_withoutContract() {
        Payment payment = firstOrder();

        assertThat(payment.getStatus()).isEqualTo(PaymentStatus.READY);
        assertThat(payment.getPeriodNo()).isEqualTo(1);
        assertThat(payment.isFirstPayment()).isTrue();
        assertThat(payment.getAutoRenewalId()).isNull();
    }

    @Test
    void renewalOrder_hasContractAndPeriod() {
        Payment payment = renewalOrder();

        assertThat(payment.getStatus()).isEqualTo(PaymentStatus.READY);
        assertThat(payment.getAutoRenewalId()).isEqualTo(7L);
        assertThat(payment.getPeriodNo()).isEqualTo(2);
        assertThat(payment.isFirstPayment()).isFalse();
        assertThat(payment.getCreatedAt()).isEqualTo(NOW);
    }

    @Test
    void renewalOrder_rejectsPeriod1_andMissingContract() {
        assertThatThrownBy(() -> Payment.renewal(1L, "r", "TOSS", "PRO", 4900, 7L, 1, NOW))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> Payment.renewal(1L, "r", "TOSS", "PRO", 4900, null, 2, NOW))
                .isInstanceOf(NullPointerException.class);
    }

    @Test
    void approve_firstPayment_linksContract_andCopiesCard() {
        Payment payment = firstOrder();

        payment.approve("pk-1", NOW, 7L, "신한", "53651011****333*");

        assertThat(payment.getStatus()).isEqualTo(PaymentStatus.APPROVED);
        assertThat(payment.getProviderPaymentKey()).isEqualTo("pk-1");
        assertThat(payment.getApprovedAt()).isEqualTo(NOW);
        assertThat(payment.getAutoRenewalId()).isEqualTo(7L);
        assertThat(payment.getCardCompany()).isEqualTo("신한");
        assertThat(payment.getCardMaskedNumber()).isEqualTo("53651011****333*");
    }

    @Test
    void approve_renewal_withDifferentContract_fails() {
        Payment payment = renewalOrder();

        assertThatThrownBy(() -> payment.approve("pk-1", NOW, 8L, "신한", "5365****"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(payment.getStatus()).isEqualTo(PaymentStatus.READY);
    }

    @Test
    void approve_requiresPaymentKey_time_andContract() {
        assertThatThrownBy(() -> firstOrder().approve(null, NOW, 7L, null, null))
                .isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> firstOrder().approve("pk", null, 7L, null, null))
                .isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> firstOrder().approve("pk", NOW, null, null, null))
                .isInstanceOf(NullPointerException.class);
    }

    @Test
    void fail_recordsCodeAndMessage_truncated() {
        Payment payment = firstOrder();

        payment.fail("REJECT_CARD_COMPANY", "가".repeat(600));

        assertThat(payment.getStatus()).isEqualTo(PaymentStatus.FAILED);
        assertThat(payment.getFailureCode()).isEqualTo("REJECT_CARD_COMPANY");
        assertThat(payment.getFailureMessage()).hasSize(500);
    }

    @Test
    void cancel_fromReady_keepsApprovalInfo_withoutContract() {
        Payment payment = firstOrder();

        payment.cancel("pk-1", NOW, "신한", "53651011****333*", "DUPLICATE_CANCELED", "중복 결제 자동 취소");

        assertThat(payment.getStatus()).isEqualTo(PaymentStatus.CANCELED);
        assertThat(payment.getProviderPaymentKey()).isEqualTo("pk-1");
        assertThat(payment.getApprovedAt()).isEqualTo(NOW);
        assertThat(payment.getCardCompany()).isEqualTo("신한");
        assertThat(payment.getFailureCode()).isEqualTo("DUPLICATE_CANCELED");
        assertThat(payment.getFailureMessage()).isEqualTo("중복 결제 자동 취소");
        assertThat(payment.getAutoRenewalId()).isNull();
    }

    @Test
    void cancel_onlyFromReady_andNeedsReason() {
        Payment approved = firstOrder();
        approved.approve("pk-1", NOW, 7L, null, null);
        // 환불 기능 없음: 승인된 결제는 취소 상태로 바꾸지 않는다
        assertThatThrownBy(() -> approved.cancel("pk-1", NOW, null, null, "X", "x"))
                .isInstanceOf(IllegalStateException.class);

        assertThatThrownBy(() -> firstOrder().cancel("pk-1", NOW, null, null, null, "x"))
                .isInstanceOf(NullPointerException.class);

        Payment canceled = firstOrder();
        canceled.cancel("pk-1", NOW, null, null, "X", "x");
        assertThatThrownBy(() -> canceled.fail("Y", "y")).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void onlyReadyPayment_canBeApprovedOrFailed() {
        Payment approved = firstOrder();
        approved.approve("pk-1", NOW, 7L, null, null);
        assertThatThrownBy(() -> approved.approve("pk-2", NOW, 7L, null, null))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> approved.fail("X", "x"))
                .isInstanceOf(IllegalStateException.class);

        Payment failed = firstOrder();
        failed.fail("X", "x");
        assertThatThrownBy(() -> failed.approve("pk-1", NOW, 7L, null, null))
                .isInstanceOf(IllegalStateException.class);
    }
}
