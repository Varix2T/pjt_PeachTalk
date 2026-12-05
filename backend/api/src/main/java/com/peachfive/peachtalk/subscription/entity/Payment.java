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

/**
 * payments 테이블 (V2__create_subscription_tables.sql, V6에서 계약·회차·카드 정보 추가).
 * 주문 생성(READY) → PG 결제 결과(APPROVED/FAILED) 순서로 진행한다.
 * 첫 결제 복구(S15P31C109-233)에서만 READY → CANCELED (승인됐지만 시스템이 취소한 결제)가 생긴다.
 * 주문번호(order_id)와 PG 거래 키는 UNIQUE라 같은 결제가 두 번 반영되지 않는다.
 *
 * 회차(period_no): 1 = 첫 결제, 2 이상 = 자동 갱신 결제
 * - 첫 결제는 주문 때 계약이 없다. 승인되는 순간 계약이 생기므로 approve에서 계약 ID를 연결한다
 * - 갱신 결제는 처음부터 계약·회차를 가진다 (같은 계약·회차에 READY·APPROVED는 하나만, DB 부분 UNIQUE)
 * 카드 정보는 결제 시점 값을 복사해 둔다. 카드 행을 지워도 결제 내역에 남는다.
 */
@Entity
@Table(name = "payments")
public class Payment {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "member_id", nullable = false)
    private Long memberId;

    @Column(name = "order_id", nullable = false, length = 64)
    private String orderId;

    @Column(name = "provider", nullable = false, length = 20)
    private String provider;   // TOSS 등 결제 채널. 채널이 늘어날 수 있어 문자열로 둔다

    @Column(name = "provider_payment_key", length = 200)
    private String providerPaymentKey;

    @Column(name = "plan_code", nullable = false, length = 20)
    private String planCode;

    @Column(name = "amount", nullable = false)
    private int amount;   // 주문 시점 가격 (승인 시 금액 검증 기준)

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 20)
    private PaymentStatus status;

    @Column(name = "failure_code", length = 100)
    private String failureCode;

    @Column(name = "failure_message", length = 500)
    private String failureMessage;

    @Column(name = "created_at", nullable = false)
    private OffsetDateTime createdAt;

    @Column(name = "approved_at")
    private OffsetDateTime approvedAt;

    @Column(name = "auto_renewal_id")
    private Long autoRenewalId;   // 첫 결제는 승인 전까지 NULL

    @Column(name = "period_no", nullable = false)
    private int periodNo = FIRST_PERIOD_NO;

    @Column(name = "card_company", length = 50)
    private String cardCompany;          // 결제에 쓴 카드 (결제 시점 값 복사)

    @Column(name = "card_masked_number", length = 30)
    private String cardMaskedNumber;

    public static final int FIRST_PERIOD_NO = 1;

    private static final int FAILURE_CODE_MAX = 100;
    private static final int FAILURE_MESSAGE_MAX = 500;

    protected Payment() {
        // JPA가 사용하는 기본 생성자
    }

    // 첫 결제 주문 생성 (회차 1, 계약 없음)
    public Payment(Long memberId, String orderId, String provider, String planCode, int amount) {
        this.memberId = memberId;
        this.orderId = orderId;
        this.provider = provider;
        this.planCode = planCode;
        this.amount = amount;
        this.status = PaymentStatus.READY;
        this.createdAt = OffsetDateTime.now();
    }

    // 자동 갱신 결제 생성 (회차 2 이상, 계약에 연결된 채로 READY)
    public static Payment renewal(Long memberId, String orderId, String provider, String planCode, int amount,
                                  Long autoRenewalId, int periodNo, OffsetDateTime createdAt) {
        Objects.requireNonNull(autoRenewalId, "autoRenewalId");
        if (periodNo <= FIRST_PERIOD_NO) {
            throw new IllegalArgumentException("갱신 결제 회차는 2 이상이어야 합니다.");
        }
        Payment payment = new Payment(memberId, orderId, provider, planCode, amount);
        payment.autoRenewalId = autoRenewalId;
        payment.periodNo = periodNo;
        payment.createdAt = createdAt;
        return payment;
    }

    // 결제 승인. READY일 때만
    // 첫 결제는 여기서 계약을 연결하고, 갱신 결제는 이미 연결된 계약과 같아야 한다
    public void approve(String providerPaymentKey, OffsetDateTime approvedAt, Long autoRenewalId,
                        String cardCompany, String cardMaskedNumber) {
        requireReady();
        Objects.requireNonNull(providerPaymentKey, "providerPaymentKey");
        Objects.requireNonNull(approvedAt, "approvedAt");
        Objects.requireNonNull(autoRenewalId, "autoRenewalId");
        if (this.autoRenewalId != null && !this.autoRenewalId.equals(autoRenewalId)) {
            throw new IllegalArgumentException("결제에 연결된 계약과 다른 계약으로 승인할 수 없습니다.");
        }
        this.status = PaymentStatus.APPROVED;
        this.providerPaymentKey = providerPaymentKey;
        this.approvedAt = approvedAt;
        this.autoRenewalId = autoRenewalId;
        this.cardCompany = cardCompany;
        this.cardMaskedNumber = cardMaskedNumber;
    }

    // 결제 실패 (카드 거절 등). READY일 때만. 코드·메시지는 컬럼 길이에 맞춰 자른다
    public void fail(String failureCode, String failureMessage) {
        requireReady();
        this.status = PaymentStatus.FAILED;
        this.failureCode = truncate(failureCode, FAILURE_CODE_MAX);
        this.failureMessage = truncate(failureMessage, FAILURE_MESSAGE_MAX);
    }

    // 결제 취소 기록. READY일 때만 (S15P31C109-233 첫 결제 복구)
    // 토스에서는 승인됐지만 우리가 늦게 확인한 결제를 시스템이 취소한 경우다 (중복 결제, 확인 전 탈퇴·이용 제한)
    // APPROVED → CANCELED 전환은 만들지 않는다. 사용자 환불은 즉시 해지의 부분 취소뿐이고(S15P31C109-385),
    // 그때도 결제는 APPROVED 그대로 두고 환불은 payment_refunds에 남긴다
    // 승인 정보(결제 키·승인 시각·카드)는 남겨서 토스 기록과 맞춰 볼 수 있게 한다. 계약에는 연결하지 않는다
    // reasonCode·reasonMessage: 취소한 이유. failure_code·failure_message 칸에 남긴다
    public void cancel(String providerPaymentKey, OffsetDateTime approvedAt, String cardCompany,
                       String cardMaskedNumber, String reasonCode, String reasonMessage) {
        requireReady();
        Objects.requireNonNull(reasonCode, "reasonCode");
        this.status = PaymentStatus.CANCELED;
        this.providerPaymentKey = providerPaymentKey;
        this.approvedAt = approvedAt;
        this.cardCompany = cardCompany;
        this.cardMaskedNumber = cardMaskedNumber;
        this.failureCode = truncate(reasonCode, FAILURE_CODE_MAX);
        this.failureMessage = truncate(reasonMessage, FAILURE_MESSAGE_MAX);
    }

    public boolean isFirstPayment() {
        return periodNo == FIRST_PERIOD_NO;
    }

    public boolean isOwnedBy(Long memberId) {
        return this.memberId.equals(memberId);
    }

    private void requireReady() {
        if (status != PaymentStatus.READY) {
            throw new IllegalStateException("READY 결제만 처리할 수 있습니다. 현재: " + status);
        }
    }

    private static String truncate(String value, int max) {
        return value == null || value.length() <= max ? value : value.substring(0, max);
    }

    public Long getId() { return id; }
    public Long getMemberId() { return memberId; }
    public String getOrderId() { return orderId; }
    public String getProvider() { return provider; }
    public String getProviderPaymentKey() { return providerPaymentKey; }
    public String getPlanCode() { return planCode; }
    public int getAmount() { return amount; }
    public PaymentStatus getStatus() { return status; }
    public String getFailureCode() { return failureCode; }
    public String getFailureMessage() { return failureMessage; }
    public OffsetDateTime getCreatedAt() { return createdAt; }
    public OffsetDateTime getApprovedAt() { return approvedAt; }
    public Long getAutoRenewalId() { return autoRenewalId; }
    public int getPeriodNo() { return periodNo; }
    public String getCardCompany() { return cardCompany; }
    public String getCardMaskedNumber() { return cardMaskedNumber; }
}
