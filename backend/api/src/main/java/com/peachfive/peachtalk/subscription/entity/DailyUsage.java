package com.peachfive.peachtalk.subscription.entity;

import jakarta.persistence.Column;
import jakarta.persistence.EmbeddedId;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

/**
 * daily_usages 테이블 (V2__create_subscription_tables.sql).
 * 회원별·날짜별(KST)·종류별 사용 횟수. 날짜가 바뀌면 새 행이 생긴다.
 */
@Entity
@Table(name = "daily_usages")
public class DailyUsage {

    @EmbeddedId
    private DailyUsageId id;

    @Column(name = "used_count", nullable = false)
    private int usedCount;

    protected DailyUsage() {
        // JPA가 사용하는 기본 생성자
    }

    // 그날 첫 사용 기록. 횟수는 0에서 시작한다
    public DailyUsage(DailyUsageId id) {
        this.id = id;
        this.usedCount = 0;
    }

    // 사용 1회 기록. 한도 확인은 호출하는 서비스가 맡는다
    public void increase() {
        this.usedCount++;
    }

    public DailyUsageId getId() { return id; }
    public int getUsedCount() { return usedCount; }
}
