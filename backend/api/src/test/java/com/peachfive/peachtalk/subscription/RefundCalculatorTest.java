package com.peachfive.peachtalk.subscription;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.peachfive.peachtalk.subscription.service.RefundCalculator;
import com.peachfive.peachtalk.subscription.service.RefundCalculator.Quote;
import java.time.OffsetDateTime;
import org.junit.jupiter.api.Test;

// 즉시 해지 환불액 계산 (S15P31C109-385). 한국 날짜 기준, 오늘은 쓴 날, 원 미만 버림. DB·Spring 없이 돈다
class RefundCalculatorTest {

    private static final int PRO = 4900;
    private static final OffsetDateTime NOV_START = at("2026-11-01T00:00:00+09:00");
    private static final OffsetDateTime NOV_END = at("2026-12-01T00:00:00+09:00");   // 30일 기간

    private static OffsetDateTime at(String isoDateTime) {
        return OffsetDateTime.parse(isoDateTime);
    }

    private static Quote novQuote(String now) {
        return RefundCalculator.quote(PRO, NOV_START, NOV_END, at(now));
    }

    @Test
    void specExample_nov11_refunds19of30Days_flooredToWon() {
        Quote quote = novQuote("2026-11-11T15:00:00+09:00");

        assertThat(quote.totalDays()).isEqualTo(30);
        assertThat(quote.remainingDays()).isEqualTo(19);   // 11/12 ~ 11/30
        assertThat(quote.refundAmount()).isEqualTo(3103);  // 4,900 × 19 ÷ 30 = 3,103.3
        assertThat(quote.hasRefund()).isTrue();
    }

    @Test
    void firstDay_todayCountsAsUsed() {
        Quote quote = novQuote("2026-11-01T09:00:00+09:00");

        assertThat(quote.remainingDays()).isEqualTo(29);
        assertThat(quote.refundAmount()).isEqualTo(4736);  // 4,900 × 29 ÷ 30 = 4,736.6
    }

    @Test
    void lastDay_hasNoRefund() {
        Quote quote = novQuote("2026-11-30T23:59:59+09:00");

        assertThat(quote.remainingDays()).isZero();
        assertThat(quote.refundAmount()).isZero();
        assertThat(quote.hasRefund()).isFalse();
    }

    @Test
    void secondToLastDay_refundsOneDay() {
        Quote quote = novQuote("2026-11-29T12:00:00+09:00");

        assertThat(quote.remainingDays()).isEqualTo(1);
        assertThat(quote.refundAmount()).isEqualTo(163);   // 4,900 ÷ 30 = 163.3
    }

    @Test
    void afterPeriodEnd_waitingForRenewal_hasNoRefund() {
        // 기간이 끝났지만 갱신 결제가 아직 반영되지 않은 상태 (299 유예)
        assertThat(novQuote("2026-12-01T00:10:00+09:00").refundAmount()).isZero();
        assertThat(novQuote("2026-12-03T10:00:00+09:00").remainingDays()).isZero();
    }

    @Test
    void midnightBoundary_usesKoreanDate() {
        // 11/11 23:59와 11/12 00:00은 하루 차이
        assertThat(novQuote("2026-11-11T23:59:59+09:00").remainingDays()).isEqualTo(19);
        assertThat(novQuote("2026-11-12T00:00:00+09:00").remainingDays()).isEqualTo(18);
    }

    @Test
    void utcInputs_areCountedInKoreanCalendar() {
        // UTC 11/11 15:30 = 한국 11/12 00:30 → 오늘은 11/12
        assertThat(novQuote("2026-11-11T15:30:00Z").remainingDays()).isEqualTo(18);
        // 기간 시각이 UTC로 들어와도 한국 날짜로 센다 (한국 11/1 0시 = UTC 10/31 15시)
        Quote quote = RefundCalculator.quote(PRO, at("2026-10-31T15:00:00Z"), at("2026-11-30T15:00:00Z"),
                at("2026-11-11T15:00:00+09:00"));
        assertThat(quote.totalDays()).isEqualTo(30);
        assertThat(quote.remainingDays()).isEqualTo(19);
    }

    @Test
    void monthLengths_28_29_31_days() {
        // 2027-02 (28일)
        Quote feb = RefundCalculator.quote(PRO, at("2027-02-01T00:00:00+09:00"), at("2027-03-01T00:00:00+09:00"),
                at("2027-02-14T10:00:00+09:00"));
        assertThat(feb.totalDays()).isEqualTo(28);
        assertThat(feb.remainingDays()).isEqualTo(14);   // 2/15 ~ 2/28
        assertThat(feb.refundAmount()).isEqualTo(2450);  // 4,900 × 14 ÷ 28

        // 2028-02 윤년 (29일)
        Quote leap = RefundCalculator.quote(PRO, at("2028-02-01T00:00:00+09:00"), at("2028-03-01T00:00:00+09:00"),
                at("2028-02-14T10:00:00+09:00"));
        assertThat(leap.totalDays()).isEqualTo(29);
        assertThat(leap.remainingDays()).isEqualTo(15);
        assertThat(leap.refundAmount()).isEqualTo(2534); // 4,900 × 15 ÷ 29 = 2,534.4

        // 2026-12 (31일)
        Quote dec = RefundCalculator.quote(PRO, at("2026-12-01T00:00:00+09:00"), at("2027-01-01T00:00:00+09:00"),
                at("2026-12-31T08:00:00+09:00"));
        assertThat(dec.totalDays()).isEqualTo(31);
        assertThat(dec.remainingDays()).isZero();
    }

    @Test
    void clampedPeriod_jan31ToFeb28() {
        // 1/31 결제 → 끝 2/28 (SubscriptionPeriods.oneMonthAfter가 말일로 맞춤) → 28일 기간
        Quote quote = RefundCalculator.quote(PRO, at("2027-01-31T00:00:00+09:00"), at("2027-02-28T00:00:00+09:00"),
                at("2027-01-31T20:00:00+09:00"));
        assertThat(quote.totalDays()).isEqualTo(28);
        assertThat(quote.remainingDays()).isEqualTo(27);
    }

    @Test
    void beforePeriodStart_isClampedToWholePeriod() {
        // 정상 흐름에서는 없지만, 기간 시작 전이어도 전체 일수를 넘지 않는다 (payment_refunds 제약)
        Quote quote = novQuote("2026-10-30T10:00:00+09:00");
        assertThat(quote.remainingDays()).isEqualTo(30);
        assertThat(quote.refundAmount()).isEqualTo(PRO);
    }

    @Test
    void largeAmount_doesNotOverflow() {
        Quote quote = RefundCalculator.quote(Integer.MAX_VALUE, NOV_START, NOV_END, at("2026-11-11T10:00:00+09:00"));
        assertThat(quote.refundAmount()).isEqualTo((int) ((long) Integer.MAX_VALUE * 19 / 30));
    }

    @Test
    void invalidInputs_areRejected() {
        assertThatThrownBy(() -> RefundCalculator.quote(0, NOV_START, NOV_END, NOV_START))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> RefundCalculator.quote(PRO, NOV_END, NOV_START, NOV_START))
                .isInstanceOf(IllegalArgumentException.class);
        // 같은 날 안에서 끝나는 기간 (0일)
        assertThatThrownBy(() -> RefundCalculator.quote(PRO, NOV_START, NOV_START.plusHours(5), NOV_START))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> RefundCalculator.quote(PRO, null, NOV_END, NOV_START))
                .isInstanceOf(NullPointerException.class);
    }
}
