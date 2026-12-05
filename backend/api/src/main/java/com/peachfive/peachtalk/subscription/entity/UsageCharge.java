package com.peachfive.peachtalk.subscription.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.Objects;

/**
 * usage_charges 테이블 (V13__create_usage_charges.sql, S15P31C109-222).
 * 요청 하나의 사용량 차감 기록. 같은 요청은 (회원, 종류, request_key)로 한 행만 생긴다.
 *
 * 상태 변화: (없음) → CHARGED → REFUNDED → CHARGED (같은 메시지 재시도) …
 * 행은 지우지 않고 상태만 바꾼다. 처음 차감 시각(createdAt)은 그대로 두고, 바뀔 때마다 updatedAt을 고친다.
 * 행을 처음 넣는 일은 UsageChargeRepository.insertIfAbsent(동시 요청에도 한 행만)가 맡는다.
 * daily_usages의 +1·−1은 이 엔티티가 아니라 호출하는 서비스가 같은 트랜잭션에서 처리한다.
 */
@Entity
@Table(name = "usage_charges")
public class UsageCharge {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "member_id", nullable = false)
    private Long memberId;

    @Enumerated(EnumType.STRING)
    @Column(name = "usage_type", nullable = false, length = 20)
    private UsageType usageType;

    @Column(name = "request_key", nullable = false, length = 200)
    private String requestKey;

    @Column(name = "usage_date", nullable = false)
    private LocalDate usageDate;   // 횟수를 센 KST 날짜. 환불은 이 날짜의 daily_usages에서 뺀다

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 20)
    private UsageChargeStatus status;

    @Column(name = "created_at", nullable = false)
    private OffsetDateTime createdAt;

    @Column(name = "updated_at", nullable = false)
    private OffsetDateTime updatedAt;

    protected UsageCharge() {
        // JPA가 사용하는 기본 생성자
    }

    public boolean isCharged() {
        return status == UsageChargeStatus.CHARGED;
    }

    // 환불 표시. CHARGED일 때만 바꾸고 true를 돌려준다
    // 이미 REFUNDED면 아무것도 하지 않고 false (같은 차감을 두 번 환불하지 않는다)
    public boolean markRefunded(OffsetDateTime now) {
        Objects.requireNonNull(now, "now");
        if (!isCharged()) {
            return false;
        }
        this.status = UsageChargeStatus.REFUNDED;
        this.updatedAt = now;
        return true;
    }

    // 환불됐던 요청을 다시 차감 표시 (답을 못 받은 메시지를 다시 보낸 경우)
    // 사용 날짜는 다시 센 날짜(오늘)로 바꾼다. REFUNDED일 때만
    public void markRecharged(LocalDate usageDate, OffsetDateTime now) {
        Objects.requireNonNull(usageDate, "usageDate");
        Objects.requireNonNull(now, "now");
        if (isCharged()) {
            throw new IllegalStateException("이미 차감된 기록은 다시 차감할 수 없습니다.");
        }
        this.status = UsageChargeStatus.CHARGED;
        this.usageDate = usageDate;
        this.updatedAt = now;
    }

    public Long getId() { return id; }
    public Long getMemberId() { return memberId; }
    public UsageType getUsageType() { return usageType; }
    public String getRequestKey() { return requestKey; }
    public LocalDate getUsageDate() { return usageDate; }
    public UsageChargeStatus getStatus() { return status; }
    public OffsetDateTime getCreatedAt() { return createdAt; }
    public OffsetDateTime getUpdatedAt() { return updatedAt; }
}
