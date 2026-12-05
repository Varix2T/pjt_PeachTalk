package com.peachfive.peachtalk.subscription.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.time.OffsetDateTime;
import java.util.Objects;

/**
 * auto_renewals 테이블 (V6__add_billing_tables.sql). 자동 갱신 계약.
 * 회원당 살아 있는(ENDED가 아닌) 계약은 하나 (DB 부분 UNIQUE).
 *
 * 상태 전환:
 *   start → ACTIVE ─cancel→ CANCEL_SCHEDULED
 *   startCanceledWithoutCard → CANCEL_SCHEDULED (첫 결제 복구에서 카드를 모를 때, S15P31C109-233)
 *   ACTIVE·CANCEL_SCHEDULED ─extendTo→ 같은 상태, 회차 +1 (갱신 결제 승인)
 *   ACTIVE·CANCEL_SCHEDULED ─end→ ENDED
 * 상태가 맞지 않으면 IllegalStateException. API 오류(409 등)로 바꾸는 건 서비스가 한다.
 * 시각은 서비스가 Clock으로 구해서 넘긴다.
 *
 * version: 낙관적 잠금. 스케줄러(갱신)·해지·탈퇴가 같은 계약을 동시에 고치면 뒤에 저장하는 쪽이 실패한다.
 */
@Entity
@Table(name = "auto_renewals")
public class AutoRenewal {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "member_id", nullable = false)
    private Long memberId;

    @Column(name = "plan_code", nullable = false, length = 20)
    private String planCode;

    @Column(name = "billing_key_id")
    private Long billingKeyId;   // ACTIVE면 항상 있음. 해지 예약·종료 계약은 NULL일 수 있다 (카드 삭제 ON DELETE SET NULL, 카드 없는 복구 계약)

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 20)
    private AutoRenewalStatus status;

    @Column(name = "current_period_no", nullable = false)
    private int currentPeriodNo;   // 지금 몇 번째 기간인지 (1부터)

    @Column(name = "current_period_end", nullable = false)
    private OffsetDateTime currentPeriodEnd;   // 현재 기간 끝 = 다음 결제 시각

    @Column(name = "started_at", nullable = false)
    private OffsetDateTime startedAt;

    @Column(name = "canceled_at")
    private OffsetDateTime canceledAt;   // 해지 버튼 누른 시각

    @Column(name = "ended_at")
    private OffsetDateTime endedAt;      // 계약이 실제로 끝난 시각

    @Enumerated(EnumType.STRING)
    @Column(name = "end_type", length = 20)
    private AutoRenewalEndType endType;

    @Version
    @Column(name = "version", nullable = false)
    private Long version;

    protected AutoRenewal() {
        // JPA가 사용하는 기본 생성자
    }

    private AutoRenewal(Long memberId, String planCode, Long billingKeyId,
                        OffsetDateTime startedAt, OffsetDateTime firstPeriodEnd) {
        this.memberId = memberId;
        this.planCode = planCode;
        this.billingKeyId = billingKeyId;
        this.status = AutoRenewalStatus.ACTIVE;
        this.currentPeriodNo = 1;
        this.startedAt = startedAt;
        this.currentPeriodEnd = firstPeriodEnd;
    }

    // 첫 결제 승인 시 계약 시작 (ACTIVE, 1회차)
    public static AutoRenewal start(Long memberId, String planCode, Long billingKeyId,
                                    OffsetDateTime startedAt, OffsetDateTime firstPeriodEnd) {
        Objects.requireNonNull(memberId, "memberId");
        Objects.requireNonNull(billingKeyId, "billingKeyId");
        validateFirstPeriod(planCode, startedAt, firstPeriodEnd);
        return new AutoRenewal(memberId, planCode, billingKeyId, startedAt, firstPeriodEnd);
    }

    // 첫 결제 복구(S15P31C109-233)에서 쓴 카드를 알 수 없을 때: 카드 없이 처음부터 해지 예약 상태로 시작
    // 토스 승인 직후 서버 저장이 실패하면 새로 등록한 카드 행이 롤백돼 빌링키를 모른다
    // 결제한 1개월은 쓰고, 기간 끝에 자동 갱신 스케줄러가 결제 없이 종료한다 (다음 달은 사용자가 다시 구독)
    // canceledAt: 복구한 시각 (사용자가 해지 버튼을 누른 것은 아니다)
    public static AutoRenewal startCanceledWithoutCard(Long memberId, String planCode, OffsetDateTime startedAt,
                                                       OffsetDateTime firstPeriodEnd, OffsetDateTime now) {
        Objects.requireNonNull(memberId, "memberId");
        Objects.requireNonNull(now, "now");
        validateFirstPeriod(planCode, startedAt, firstPeriodEnd);
        AutoRenewal contract = new AutoRenewal(memberId, planCode, null, startedAt, firstPeriodEnd);
        contract.status = AutoRenewalStatus.CANCEL_SCHEDULED;
        contract.canceledAt = now;
        return contract;
    }

    private static void validateFirstPeriod(String planCode, OffsetDateTime startedAt, OffsetDateTime firstPeriodEnd) {
        if (Subscription.FREE_PLAN_CODE.equals(planCode)) {
            throw new IllegalArgumentException("FREE 플랜은 자동 갱신 계약을 만들 수 없습니다.");
        }
        if (!firstPeriodEnd.isAfter(startedAt)) {
            throw new IllegalArgumentException("기간 끝은 시작 시각보다 뒤여야 합니다.");
        }
    }

    // 해지: 기간 끝까지 이용하고 종료. ACTIVE일 때만 (해지 취소 없음)
    public void cancel(OffsetDateTime now) {
        if (status != AutoRenewalStatus.ACTIVE) {
            throw new IllegalStateException("ACTIVE 계약만 해지할 수 있습니다. 현재: " + status);
        }
        this.status = AutoRenewalStatus.CANCEL_SCHEDULED;
        this.canceledAt = now;
    }

    // 갱신 결제 승인 후 다음 기간으로 넘어간다 (회차 +1)
    // 해지 예약 상태에서도 허용: 갱신 결제가 승인된 직후 해지가 들어온 경우 결제를 반영하고 해지는 유지한다
    public void extendTo(OffsetDateTime newPeriodEnd) {
        requireLive();
        if (!newPeriodEnd.isAfter(currentPeriodEnd)) {
            throw new IllegalArgumentException("새 기간 끝은 현재 기간 끝보다 뒤여야 합니다.");
        }
        this.currentPeriodNo += 1;
        this.currentPeriodEnd = newPeriodEnd;
    }

    // 계약 종료 (해지 후 만료, 갱신 결제 거절, 탈퇴, 즉시 해지 TERMINATED)
    // 즉시 해지는 ACTIVE·CANCEL_SCHEDULED 모두 바로 끝낸다. 남은 기간 환불은 서비스가 payment_refunds로 처리한다
    public void end(AutoRenewalEndType type, OffsetDateTime now) {
        Objects.requireNonNull(type, "type");
        requireLive();
        this.status = AutoRenewalStatus.ENDED;
        this.endType = type;
        this.endedAt = now;
    }

    // 살아 있는 계약 = 아직 끝나지 않음 (ACTIVE 또는 CANCEL_SCHEDULED)
    public boolean isLive() {
        return status != AutoRenewalStatus.ENDED;
    }

    public boolean isOwnedBy(Long memberId) {
        return this.memberId.equals(memberId);
    }

    private void requireLive() {
        if (!isLive()) {
            throw new IllegalStateException("이미 종료된 계약입니다.");
        }
    }

    public Long getId() { return id; }
    public Long getMemberId() { return memberId; }
    public String getPlanCode() { return planCode; }
    public Long getBillingKeyId() { return billingKeyId; }
    public AutoRenewalStatus getStatus() { return status; }
    public int getCurrentPeriodNo() { return currentPeriodNo; }
    public OffsetDateTime getCurrentPeriodEnd() { return currentPeriodEnd; }
    public OffsetDateTime getStartedAt() { return startedAt; }
    public OffsetDateTime getCanceledAt() { return canceledAt; }
    public OffsetDateTime getEndedAt() { return endedAt; }
    public AutoRenewalEndType getEndType() { return endType; }
    public Long getVersion() { return version; }
}
