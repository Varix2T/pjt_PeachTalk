package com.peachfive.peachtalk.subscription.service;

import com.peachfive.peachtalk.common.config.ClockConfig;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.temporal.ChronoUnit;
import java.util.Objects;

// 즉시 해지(SUB-6)·환불 미리보기(SUB-7)의 남은 기간 환불액 계산 (S15P31C109-385)
// 이용 기간과 같이 한국 날짜로 센다 (SubscriptionPeriods: 결제일 0시 ~ 한 달 뒤 같은 날 0시)
//
// 전체 일수 = 끝나는 날 − 시작일
// 남은 일수 = 끝나는 날 − 오늘 − 1   (오늘은 쓴 날로 친다. 0보다 작으면 0, 전체 일수보다 크면 전체 일수)
// 환불액   = 결제 금액 × 남은 일수 ÷ 전체 일수, 원 미만 버림. 사용량은 빼지 않는다
//
// 예) 11/1 결제(4,900원, 기간 11/1 0시 ~ 12/1 0시)를 11/11에 해지
//     전체 30일, 남은 날 11/12 ~ 11/30 = 19일 → 4,900 × 19 ÷ 30 = 3,103.3 → 3,103원
// 기간이 끝나고 갱신을 기다리는 중이면 남은 일수가 0이라 환불액도 0
public final class RefundCalculator {

    private RefundCalculator() {
    }

    // totalDays·remainingDays는 payment_refunds에 계산 근거로 그대로 저장한다
    public record Quote(int totalDays, int remainingDays, int refundAmount) {

        public boolean hasRefund() {
            return refundAmount > 0;
        }
    }

    public static Quote quote(int paidAmount, OffsetDateTime periodStart, OffsetDateTime periodEnd, OffsetDateTime now) {
        Objects.requireNonNull(periodStart, "periodStart");
        Objects.requireNonNull(periodEnd, "periodEnd");
        Objects.requireNonNull(now, "now");
        if (paidAmount <= 0) {
            throw new IllegalArgumentException("결제 금액은 1원 이상이어야 합니다.");
        }
        LocalDate startDate = koreanDate(periodStart);
        LocalDate endDate = koreanDate(periodEnd);
        LocalDate today = koreanDate(now);

        long totalDays = ChronoUnit.DAYS.between(startDate, endDate);
        if (totalDays <= 0) {
            throw new IllegalArgumentException("기간 끝은 시작일보다 뒤 날짜여야 합니다. 시작: " + periodStart + ", 끝: " + periodEnd);
        }
        long remainingDays = Math.min(totalDays, Math.max(0, ChronoUnit.DAYS.between(today, endDate) - 1));
        long refundAmount = (long) paidAmount * remainingDays / totalDays;   // 정수 나눗셈 = 원 미만 버림
        return new Quote((int) totalDays, (int) remainingDays, (int) refundAmount);
    }

    private static LocalDate koreanDate(OffsetDateTime time) {
        return time.atZoneSameInstant(ClockConfig.KST).toLocalDate();
    }
}
