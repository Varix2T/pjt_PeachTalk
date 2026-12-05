package com.peachfive.peachtalk.subscription.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Embeddable;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import java.time.LocalDate;

/** daily_usages의 기본 키 (member_id + usage_date + usage_type). usage_date는 KST 날짜 */
@Embeddable
public record DailyUsageId(
        @Column(name = "member_id")
        Long memberId,

        @Column(name = "usage_date")
        LocalDate usageDate,

        @Enumerated(EnumType.STRING)
        @Column(name = "usage_type", length = 20)
        UsageType usageType) {
}
