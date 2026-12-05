package com.peachfive.peachtalk.subscription.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.OffsetDateTime;
import java.util.Objects;
import java.util.UUID;

/**
 * payment_refunds 테이블 (V21__add_payment_refunds.sql, S15P31C109-385).
 * 즉시 해지(SUB-6) 때 해지한 이용 기간의 결제를 토스 부분 취소로 일부 돌려준 기록. 결제 하나에 한 번 (DB UNIQUE).
 *
 * 상태 전환: request → REQUESTED ─complete→ DONE
 *                              └─fail────→ FAILED
 * REQUESTED에서만 바꿀 수 있고, 상태가 맞지 않으면 IllegalStateException.
 * 시각은 서비스가 Clock으로 구해서 넘긴다.
 *
 * 금액 계산(남은 일수·전체 일수)은 서비스가 하고, 이 엔티티는 계산 근거를 그대로 저장한다.
 */
@Entity
@Table(name = "payment_refunds")
public class PaymentRefund {

    private static final String IDEMPOTENCY_KEY_PREFIX = "refund_";
    private static final int FAILURE_CODE_MAX = 100;
    private static final int FAILURE_MESSAGE_MAX = 500;

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "payment_id", nullable = false)
    private Long paymentId;

    @Column(name = "member_id", nullable = false)
    private Long memberId;

    @Column(name = "auto_renewal_id", nullable = false)
    private Long autoRenewalId;

    @Column(name = "amount", nullable = false)
    private int amount;

    @Column(name = "remaining_days", nullable = false)
    private int remainingDays;

    @Column(name = "total_days", nullable = false)
    private int totalDays;

    @Column(name = "period_end", nullable = false)
    private OffsetDateTime periodEnd;   // 해지 전 원래 기간 끝

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 20)
    private PaymentRefundStatus status;

    @Column(name = "idempotency_key", nullable = false, length = 64)
    private String idempotencyKey;

    @Column(name = "provider_transaction_key", length = 200)
    private String providerTransactionKey;

    @Column(name = "failure_code", length = 100)
    private String failureCode;

    @Column(name = "failure_message", length = 500)
    private String failureMessage;

    @Column(name = "requested_at", nullable = false)
    private OffsetDateTime requestedAt;

    @Column(name = "completed_at")
    private OffsetDateTime completedAt;

    protected PaymentRefund() {
        // JPA가 사용하는 기본 생성자
    }

    // 환불 요청 기록 (REQUESTED). 토스 멱등키는 여기서 랜덤으로 만든다
    // (팀원이 같은 토스 테스트 키를 써서 결제 ID 같은 값으로 만들면 다른 사람 DB의 환불과 겹친다)
    public static PaymentRefund request(Long paymentId, Long memberId, Long autoRenewalId, int amount,
                                        int remainingDays, int totalDays, OffsetDateTime periodEnd,
                                        OffsetDateTime now) {
        Objects.requireNonNull(paymentId, "paymentId");
        Objects.requireNonNull(memberId, "memberId");
        Objects.requireNonNull(autoRenewalId, "autoRenewalId");
        Objects.requireNonNull(periodEnd, "periodEnd");
        Objects.requireNonNull(now, "now");
        if (amount <= 0) {
            throw new IllegalArgumentException("환불 금액은 1원 이상이어야 합니다. 0원이면 환불 기록을 만들지 않는다.");
        }
        if (totalDays <= 0 || remainingDays < 1 || remainingDays > totalDays) {
            throw new IllegalArgumentException("남은 일수는 1 이상 전체 일수 이하여야 합니다. 남은: "
                    + remainingDays + ", 전체: " + totalDays);
        }
        PaymentRefund refund = new PaymentRefund();
        refund.paymentId = paymentId;
        refund.memberId = memberId;
        refund.autoRenewalId = autoRenewalId;
        refund.amount = amount;
        refund.remainingDays = remainingDays;
        refund.totalDays = totalDays;
        refund.periodEnd = periodEnd;
        refund.status = PaymentRefundStatus.REQUESTED;
        refund.idempotencyKey = IDEMPOTENCY_KEY_PREFIX + UUID.randomUUID().toString().replace("-", "");
        refund.requestedAt = now;
        return refund;
    }

    // 토스 부분 취소 완료
    // completedAt: 토스가 알려 준 취소 시각 (없으면 부른 쪽의 지금)
    public void complete(String providerTransactionKey, OffsetDateTime completedAt) {
        requireRequested();
        Objects.requireNonNull(providerTransactionKey, "providerTransactionKey");
        Objects.requireNonNull(completedAt, "completedAt");
        this.status = PaymentRefundStatus.DONE;
        this.providerTransactionKey = providerTransactionKey;
        this.completedAt = completedAt;
    }

    // 토스가 거절함, 또는 복구가 결과 확인을 포기함(RefundRecoveryService.UNCONFIRMED_CODE). 코드·메시지는 컬럼 길이에 맞춰 자른다
    public void fail(String failureCode, String failureMessage, OffsetDateTime now) {
        requireRequested();
        Objects.requireNonNull(failureCode, "failureCode");
        Objects.requireNonNull(now, "now");
        this.status = PaymentRefundStatus.FAILED;
        this.failureCode = truncate(failureCode, FAILURE_CODE_MAX);
        this.failureMessage = truncate(failureMessage, FAILURE_MESSAGE_MAX);
        this.completedAt = now;
    }

    public boolean isRequested() {
        return status == PaymentRefundStatus.REQUESTED;
    }

    private void requireRequested() {
        if (!isRequested()) {
            throw new IllegalStateException("REQUESTED 환불만 처리할 수 있습니다. 현재: " + status);
        }
    }

    private static String truncate(String value, int max) {
        return value == null || value.length() <= max ? value : value.substring(0, max);
    }

    public Long getId() { return id; }
    public Long getPaymentId() { return paymentId; }
    public Long getMemberId() { return memberId; }
    public Long getAutoRenewalId() { return autoRenewalId; }
    public int getAmount() { return amount; }
    public int getRemainingDays() { return remainingDays; }
    public int getTotalDays() { return totalDays; }
    public OffsetDateTime getPeriodEnd() { return periodEnd; }
    public PaymentRefundStatus getStatus() { return status; }
    public String getIdempotencyKey() { return idempotencyKey; }
    public String getProviderTransactionKey() { return providerTransactionKey; }
    public String getFailureCode() { return failureCode; }
    public String getFailureMessage() { return failureMessage; }
    public OffsetDateTime getRequestedAt() { return requestedAt; }
    public OffsetDateTime getCompletedAt() { return completedAt; }
}
