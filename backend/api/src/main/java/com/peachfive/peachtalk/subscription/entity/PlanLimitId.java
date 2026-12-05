package com.peachfive.peachtalk.subscription.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Embeddable;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;

/** plan_limits의 기본 키 (plan_code + limit_type) */
@Embeddable
public record PlanLimitId(
        @Column(name = "plan_code", length = 20)
        String planCode,

        @Enumerated(EnumType.STRING)
        @Column(name = "limit_type", length = 30)
        LimitType limitType) {
}
