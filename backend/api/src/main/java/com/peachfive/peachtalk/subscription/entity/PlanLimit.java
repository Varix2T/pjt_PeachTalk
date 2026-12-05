package com.peachfive.peachtalk.subscription.entity;

import jakarta.persistence.Column;
import jakarta.persistence.EmbeddedId;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

/**
 * plan_limits 테이블 (V2__create_subscription_tables.sql, 초기값은 V3).
 * 행이 없으면 해당 기능 미제공으로 본다.
 */
@Entity
@Table(name = "plan_limits")
public class PlanLimit {

    @EmbeddedId
    private PlanLimitId id;

    @Column(name = "limit_value", nullable = false)
    private int limitValue;

    protected PlanLimit() {
        // JPA가 사용하는 기본 생성자
    }

    public PlanLimitId getId() { return id; }
    public String getPlanCode() { return id.planCode(); }
    public LimitType getLimitType() { return id.limitType(); }
    public int getLimitValue() { return limitValue; }
}
