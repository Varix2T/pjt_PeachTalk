package com.peachfive.peachtalk.subscription;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.peachfive.peachtalk.subscription.entity.PaymentRefund;
import com.peachfive.peachtalk.subscription.entity.PaymentRefundStatus;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;

// 환불 기록 상태 전환 규칙 (S15P31C109-385, 스프링·DB 없이 단위 테스트)
class PaymentRefundTest {

    private static final OffsetDateTime NOW = OffsetDateTime.of(2026, 11, 11, 15, 0, 0, 0, ZoneOffset.ofHours(9));
    private static final OffsetDateTime PERIOD_END = OffsetDateTime.of(2026, 12, 1, 0, 0, 0, 0, ZoneOffset.ofHours(9));

    private static PaymentRefund requested() {
        return PaymentRefund.request(31L, 1L, 7L, 3103, 19, 30, PERIOD_END, NOW);
    }

    @Test
    void request_isRequested_withCalculationBasis() {
        PaymentRefund refund = requested();

        assertThat(refund.getStatus()).isEqualTo(PaymentRefundStatus.REQUESTED);
        assertThat(refund.isRequested()).isTrue();
        assertThat(refund.getAmount()).isEqualTo(3103);
        assertThat(refund.getRemainingDays()).isEqualTo(19);
        assertThat(refund.getTotalDays()).isEqualTo(30);
        assertThat(refund.getPeriodEnd()).isEqualTo(PERIOD_END);
        assertThat(refund.getRequestedAt()).isEqualTo(NOW);
        assertThat(refund.getCompletedAt()).isNull();
    }

    @Test
    void request_makesRandomIdempotencyKey_withinTossAndColumnLimits() {
        String key = requested().getIdempotencyKey();

        assertThat(key).startsWith("refund_").hasSizeLessThanOrEqualTo(64).matches("[A-Za-z0-9_]+");
        assertThat(requested().getIdempotencyKey()).isNotEqualTo(key);
    }

    @Test
    void request_rejectsZeroAmountOrWrongDays() {
        assertThatThrownBy(() -> PaymentRefund.request(31L, 1L, 7L, 0, 19, 30, PERIOD_END, NOW))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> PaymentRefund.request(31L, 1L, 7L, 100, 0, 30, PERIOD_END, NOW))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> PaymentRefund.request(31L, 1L, 7L, 100, 31, 30, PERIOD_END, NOW))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> PaymentRefund.request(31L, 1L, 7L, 100, 1, 0, PERIOD_END, NOW))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void complete_recordsTransactionAndTime() {
        PaymentRefund refund = requested();

        refund.complete("tx_refund_1", NOW.plusSeconds(2));

        assertThat(refund.getStatus()).isEqualTo(PaymentRefundStatus.DONE);
        assertThat(refund.getProviderTransactionKey()).isEqualTo("tx_refund_1");
        assertThat(refund.getCompletedAt()).isEqualTo(NOW.plusSeconds(2));
        assertThat(refund.isRequested()).isFalse();
    }

    @Test
    void fail_recordsReason_truncatedToColumnLength() {
        PaymentRefund refund = requested();

        refund.fail("NOT_CANCELABLE_AMOUNT", "가".repeat(600), NOW.plusSeconds(2));

        assertThat(refund.getStatus()).isEqualTo(PaymentRefundStatus.FAILED);
        assertThat(refund.getFailureCode()).isEqualTo("NOT_CANCELABLE_AMOUNT");
        assertThat(refund.getFailureMessage()).hasSize(500);
        assertThat(refund.getCompletedAt()).isEqualTo(NOW.plusSeconds(2));
    }

    @Test
    void completeOrFail_onlyFromRequested() {
        PaymentRefund done = requested();
        done.complete("tx_refund_1", NOW);
        assertThatThrownBy(() -> done.complete("tx_refund_2", NOW)).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> done.fail("NOT_CANCELABLE_PAYMENT", null, NOW)).isInstanceOf(IllegalStateException.class);

        PaymentRefund failed = requested();
        failed.fail("NOT_CANCELABLE_PAYMENT", null, NOW);
        assertThatThrownBy(() -> failed.complete("tx_refund_1", NOW)).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void completeOrFail_requiresKeyOrCode() {
        assertThatThrownBy(() -> requested().complete(null, NOW)).isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> requested().fail(null, "메시지", NOW)).isInstanceOf(NullPointerException.class);
    }
}
