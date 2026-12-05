package com.peachfive.peachtalk.subscription;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.peachfive.peachtalk.subscription.service.SubscriptionPeriods;
import java.time.OffsetDateTime;
import org.junit.jupiter.api.Test;

// 이용 기간이 한국 날짜 기준(결제일 0시 ~ 한 달 뒤 같은 날 0시)으로 계산되는지 확인한다. DB·Spring 없이 돈다
class SubscriptionPeriodsTest {

    private static OffsetDateTime at(String isoDateTime) {
        return OffsetDateTime.parse(isoDateTime);
    }

    @Test
    void afternoonPayment_startsAtMidnightOfThatDay() {
        assertThat(SubscriptionPeriods.startOfPaidDay(at("2026-11-02T15:00:00+09:00")))
                .isEqualTo(at("2026-11-02T00:00:00+09:00"));
    }

    @Test
    void justBeforeMidnight_isStillThatDay() {
        assertThat(SubscriptionPeriods.startOfPaidDay(at("2026-11-02T23:59:59.999999+09:00")))
                .isEqualTo(at("2026-11-02T00:00:00+09:00"));
    }

    @Test
    void utcInput_usesKoreanDate() {
        // UTC 11/1 16:30 = 한국 11/2 01:30
        assertThat(SubscriptionPeriods.startOfPaidDay(at("2026-11-01T16:30:00Z")))
                .isEqualTo(at("2026-11-02T00:00:00+09:00"));
        // UTC 11/2 14:59 = 한국 11/2 23:59
        assertThat(SubscriptionPeriods.startOfPaidDay(at("2026-11-02T14:59:00Z")))
                .isEqualTo(at("2026-11-02T00:00:00+09:00"));
    }

    @Test
    void periodEnds_sameDayNextMonth_atMidnight() {
        OffsetDateTime start = SubscriptionPeriods.startOfPaidDay(at("2026-11-02T15:00:00+09:00"));

        assertThat(SubscriptionPeriods.oneMonthAfter(start)).isEqualTo(at("2026-12-02T00:00:00+09:00"));
    }

    @Test
    void yearEnd_rollsOverToNextYear() {
        assertThat(SubscriptionPeriods.oneMonthAfter(at("2026-12-15T00:00:00+09:00")))
                .isEqualTo(at("2027-01-15T00:00:00+09:00"));
    }

    @Test
    void monthEnd_clampsToLastDayOfNextMonth() {
        assertThat(SubscriptionPeriods.oneMonthAfter(at("2027-01-31T00:00:00+09:00")))
                .isEqualTo(at("2027-02-28T00:00:00+09:00"));
        // 윤년
        assertThat(SubscriptionPeriods.oneMonthAfter(at("2028-01-31T00:00:00+09:00")))
                .isEqualTo(at("2028-02-29T00:00:00+09:00"));
        assertThat(SubscriptionPeriods.oneMonthAfter(at("2026-03-31T00:00:00+09:00")))
                .isEqualTo(at("2026-04-30T00:00:00+09:00"));
    }

    @Test
    void utcStart_isComputedInKoreanCalendar() {
        // 한국 1/31 00:00 = UTC 1/30 15:00. UTC 달력으로 더하면 2/28이 아니라 엉뚱한 값이 될 수 있다
        assertThat(SubscriptionPeriods.oneMonthAfter(at("2027-01-30T15:00:00Z")))
                .isEqualTo(at("2027-02-28T00:00:00+09:00"));
    }

    @Test
    void nullInput_isRejected() {
        assertThatThrownBy(() -> SubscriptionPeriods.startOfPaidDay(null)).isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> SubscriptionPeriods.oneMonthAfter(null)).isInstanceOf(NullPointerException.class);
    }
}
