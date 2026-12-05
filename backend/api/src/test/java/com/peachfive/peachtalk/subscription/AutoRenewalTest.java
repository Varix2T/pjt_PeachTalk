package com.peachfive.peachtalk.subscription;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.peachfive.peachtalk.subscription.entity.AutoRenewal;
import com.peachfive.peachtalk.subscription.entity.AutoRenewalEndType;
import com.peachfive.peachtalk.subscription.entity.AutoRenewalStatus;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;

// 자동 갱신 계약 상태 전환 규칙 (스프링·DB 없이 단위 테스트)
class AutoRenewalTest {

    private static final OffsetDateTime START = OffsetDateTime.of(2026, 11, 1, 10, 0, 0, 0, ZoneOffset.ofHours(9));
    private static final OffsetDateTime FIRST_END = START.plusMonths(1);

    private static AutoRenewal active() {
        return AutoRenewal.start(1L, "PRO", 10L, START, FIRST_END);
    }

    @Test
    void start_isActive_firstPeriod() {
        AutoRenewal renewal = active();

        assertThat(renewal.getStatus()).isEqualTo(AutoRenewalStatus.ACTIVE);
        assertThat(renewal.getCurrentPeriodNo()).isEqualTo(1);
        assertThat(renewal.getCurrentPeriodEnd()).isEqualTo(FIRST_END);
        assertThat(renewal.getStartedAt()).isEqualTo(START);
        assertThat(renewal.isLive()).isTrue();
        assertThat(renewal.isOwnedBy(1L)).isTrue();
        assertThat(renewal.isOwnedBy(2L)).isFalse();
    }

    @Test
    void start_rejectsFreePlan_missingCard_andWrongPeriod() {
        assertThatThrownBy(() -> AutoRenewal.start(1L, "FREE", 10L, START, FIRST_END))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> AutoRenewal.start(1L, "PRO", null, START, FIRST_END))
                .isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> AutoRenewal.start(1L, "PRO", 10L, START, START))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void startCanceledWithoutCard_isCancelScheduled_withoutCard() {
        OffsetDateTime now = START.plusHours(1);

        AutoRenewal renewal = AutoRenewal.startCanceledWithoutCard(1L, "PRO", START, FIRST_END, now);

        assertThat(renewal.getStatus()).isEqualTo(AutoRenewalStatus.CANCEL_SCHEDULED);
        assertThat(renewal.getBillingKeyId()).isNull();
        assertThat(renewal.getCanceledAt()).isEqualTo(now);
        assertThat(renewal.getCurrentPeriodNo()).isEqualTo(1);
        assertThat(renewal.getCurrentPeriodEnd()).isEqualTo(FIRST_END);
        assertThat(renewal.isLive()).isTrue();
        // 이미 해지 예약이라 다시 해지할 수 없다
        assertThatThrownBy(() -> renewal.cancel(now)).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void startCanceledWithoutCard_rejectsFreePlan_andWrongPeriod() {
        assertThatThrownBy(() -> AutoRenewal.startCanceledWithoutCard(1L, "FREE", START, FIRST_END, START))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> AutoRenewal.startCanceledWithoutCard(1L, "PRO", START, START, START))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> AutoRenewal.startCanceledWithoutCard(1L, "PRO", START, FIRST_END, null))
                .isInstanceOf(NullPointerException.class);
    }

    @Test
    void cancel_fromActive_schedulesCancel() {
        AutoRenewal renewal = active();
        OffsetDateTime now = START.plusDays(3);

        renewal.cancel(now);

        assertThat(renewal.getStatus()).isEqualTo(AutoRenewalStatus.CANCEL_SCHEDULED);
        assertThat(renewal.getCanceledAt()).isEqualTo(now);
        assertThat(renewal.isLive()).isTrue();   // 기간 끝까지는 살아 있음
    }

    @Test
    void cancel_twice_orAfterEnd_fails() {
        AutoRenewal canceled = active();
        canceled.cancel(START.plusDays(1));
        assertThatThrownBy(() -> canceled.cancel(START.plusDays(2)))
                .isInstanceOf(IllegalStateException.class);

        AutoRenewal ended = active();
        ended.end(AutoRenewalEndType.PAYMENT_FAILED, FIRST_END);
        assertThatThrownBy(() -> ended.cancel(FIRST_END.plusDays(1)))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void extendTo_movesToNextPeriod() {
        AutoRenewal renewal = active();
        OffsetDateTime secondEnd = FIRST_END.plusMonths(1);

        renewal.extendTo(secondEnd);

        assertThat(renewal.getCurrentPeriodNo()).isEqualTo(2);
        assertThat(renewal.getCurrentPeriodEnd()).isEqualTo(secondEnd);
        assertThat(renewal.getStatus()).isEqualTo(AutoRenewalStatus.ACTIVE);
    }

    @Test
    void extendTo_whileCancelScheduled_keepsCancel() {
        // 갱신 결제 승인 직후 해지가 들어온 경우: 결제는 반영하고 해지는 유지
        AutoRenewal renewal = active();
        renewal.cancel(FIRST_END.minusMinutes(1));

        renewal.extendTo(FIRST_END.plusMonths(1));

        assertThat(renewal.getCurrentPeriodNo()).isEqualTo(2);
        assertThat(renewal.getStatus()).isEqualTo(AutoRenewalStatus.CANCEL_SCHEDULED);
    }

    @Test
    void extendTo_rejectsEndedContract_andEarlierEnd() {
        AutoRenewal renewal = active();
        assertThatThrownBy(() -> renewal.extendTo(FIRST_END))
                .isInstanceOf(IllegalArgumentException.class);

        renewal.end(AutoRenewalEndType.WITHDRAWN, START.plusDays(5));
        assertThatThrownBy(() -> renewal.extendTo(FIRST_END.plusMonths(1)))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void end_recordsTypeAndTime() {
        AutoRenewal renewal = active();
        renewal.cancel(START.plusDays(1));

        renewal.end(AutoRenewalEndType.EXPIRED, FIRST_END);

        assertThat(renewal.getStatus()).isEqualTo(AutoRenewalStatus.ENDED);
        assertThat(renewal.getEndType()).isEqualTo(AutoRenewalEndType.EXPIRED);
        assertThat(renewal.getEndedAt()).isEqualTo(FIRST_END);
        assertThat(renewal.isLive()).isFalse();
    }

    // 즉시 해지 (S15P31C109-385): ACTIVE·CANCEL_SCHEDULED 모두 바로 끝낼 수 있다
    @Test
    void terminate_fromActiveOrCancelScheduled_endsWithTerminated() {
        AutoRenewal active = active();
        active.end(AutoRenewalEndType.TERMINATED, START.plusDays(10));
        assertThat(active.getStatus()).isEqualTo(AutoRenewalStatus.ENDED);
        assertThat(active.getEndType()).isEqualTo(AutoRenewalEndType.TERMINATED);
        assertThat(active.getEndedAt()).isEqualTo(START.plusDays(10));

        AutoRenewal scheduled = active();
        scheduled.cancel(START.plusDays(1));
        scheduled.end(AutoRenewalEndType.TERMINATED, START.plusDays(10));
        assertThat(scheduled.getEndType()).isEqualTo(AutoRenewalEndType.TERMINATED);
        assertThat(scheduled.getCanceledAt()).isEqualTo(START.plusDays(1));   // 해지 예약 시각은 남는다
    }

    @Test
    void end_twice_orWithoutType_fails() {
        AutoRenewal renewal = active();
        assertThatThrownBy(() -> renewal.end(null, FIRST_END))
                .isInstanceOf(NullPointerException.class);

        renewal.end(AutoRenewalEndType.PAYMENT_FAILED, FIRST_END);
        assertThatThrownBy(() -> renewal.end(AutoRenewalEndType.WITHDRAWN, FIRST_END.plusDays(1)))
                .isInstanceOf(IllegalStateException.class);
    }
}
