package com.peachfive.peachtalk.subscription.dto;

import java.util.Objects;

// 승인된 결제의 일부 금액 취소 요청 (S15P31C109-385 즉시 해지 환불)
// providerPaymentKey: 취소할 결제의 PG 거래 키 (payments.provider_payment_key)
// cancelAmount: 취소할 금액 (원). 1 이상이고 남은 취소 가능 금액 이하
// idempotencyKey: 환불 기록마다 하나. 같은 키로 다시 요청하면 채널이 첫 결과를 그대로 돌려준다 (토스 15일)
// reason: 채널에 남는 취소 사유
public record PartialCancelRequest(String providerPaymentKey, int cancelAmount, String idempotencyKey, String reason) {

    public PartialCancelRequest {
        Objects.requireNonNull(providerPaymentKey, "providerPaymentKey");
        Objects.requireNonNull(idempotencyKey, "idempotencyKey");
        Objects.requireNonNull(reason, "reason");
        if (cancelAmount <= 0) {
            throw new IllegalArgumentException("취소 금액은 1원 이상이어야 합니다.");
        }
    }
}
