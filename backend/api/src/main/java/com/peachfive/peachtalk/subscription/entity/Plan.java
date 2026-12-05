package com.peachfive.peachtalk.subscription.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

/**
 * plans 테이블 (V2__create_subscription_tables.sql, 초기값은 V3).
 * 가격은 코드에 고정하지 않고 이 테이블에서 관리한다.
 */
@Entity
@Table(name = "plans")
public class Plan {

    @Id
    @Column(name = "code", length = 20)
    private String code;   // FREE, PRO, MAX

    @Column(name = "name", nullable = false, length = 50)
    private String name;

    @Column(name = "monthly_price", nullable = false)
    private int monthlyPrice;

    @Column(name = "active", nullable = false)
    private boolean active;

    protected Plan() {
        // JPA가 사용하는 기본 생성자
    }

    public String getCode() { return code; }
    public String getName() { return name; }
    public int getMonthlyPrice() { return monthlyPrice; }
    public boolean isActive() { return active; }
}
