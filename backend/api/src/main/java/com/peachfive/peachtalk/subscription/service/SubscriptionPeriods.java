package com.peachfive.peachtalk.subscription.service;

import com.peachfive.peachtalk.common.config.ClockConfig;
import java.time.OffsetDateTime;
import java.util.Objects;

// 이용 기간 계산. 시각과 상관없이 한국 날짜 기준으로 한 달
// 예) 11/2 15:00 결제 → 11/2 00:00 ~ 12/2 00:00 (12월 1일 하루 끝까지 이용, 다음 결제일 12월 2일)
// 끝 시각을 다음 기간의 시작으로 쓰면 기간이 겹치거나 비지 않는다
// 구독 시작(224)과 자동 갱신(226)이 같이 쓴다
public final class SubscriptionPeriods {

    private SubscriptionPeriods() {
    }

    // 결제한 한국 날짜의 0시 (+09:00). UTC로 들어와도 한국 날짜로 바꿔서 계산한다
    // 예) 2026-11-01T16:30Z = 한국 11/2 01:30 → 2026-11-02T00:00+09:00
    public static OffsetDateTime startOfPaidDay(OffsetDateTime paidAt) {
        Objects.requireNonNull(paidAt, "paidAt");
        return paidAt.atZoneSameInstant(ClockConfig.KST)
                .toLocalDate()
                .atStartOfDay(ClockConfig.KST)
                .toOffsetDateTime();
    }

    // 기간 시작 + 1개월 (한국 날짜 기준)
    // 다음 달에 같은 날이 없으면 그 달 마지막 날로 맞춘다 (1/31 → 2/28)
    // 다음 갱신 때 다시 31일로 돌아가는 처리는 226에서 한다
    public static OffsetDateTime oneMonthAfter(OffsetDateTime periodStart) {
        Objects.requireNonNull(periodStart, "periodStart");
        return periodStart.atZoneSameInstant(ClockConfig.KST)
                .plusMonths(1)
                .toOffsetDateTime();
    }
}
