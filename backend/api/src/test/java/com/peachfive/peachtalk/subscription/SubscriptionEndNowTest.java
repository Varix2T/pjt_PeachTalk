package com.peachfive.peachtalk.subscription;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.peachfive.peachtalk.subscription.entity.Subscription;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;

// 즉시 해지 때 이용 기간 끝을 지금으로 당기는 규칙 (S15P31C109-385, 스프링·DB 없이 단위 테스트)
class SubscriptionEndNowTest {

    private static final OffsetDateTime START = OffsetDateTime.of(2026, 11, 1, 0, 0, 0, 0, ZoneOffset.ofHours(9));
    private static final OffsetDateTime END = START.plusMonths(1);

    private static Subscription paid() {
        return Subscription.paid(1L, "PRO", 31L, START, END);
    }

    @Test
    void endNow_insidePeriod_movesExpiresAtToNow() {
        Subscription subscription = paid();
        OffsetDateTime now = START.plusDays(10).plusHours(15);

        subscription.endNow(now);

        assertThat(subscription.getExpiresAt()).isEqualTo(now);
        assertThat(subscription.getStartedAt()).isEqualTo(START);
    }

    @Test
    void endNow_atOrAfterEnd_orAtStart_fails() {
        assertThatThrownBy(() -> paid().endNow(END)).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> paid().endNow(END.plusDays(1))).isInstanceOf(IllegalStateException.class);
        // 시작 시각과 같으면 expires_at > started_at 제약(ck_subscriptions_period)에 걸린다
        assertThatThrownBy(() -> paid().endNow(START)).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void endNow_freeSubscription_fails() {
        assertThatThrownBy(() -> Subscription.free(1L).endNow(START))
                .isInstanceOf(IllegalStateException.class);
    }
}
