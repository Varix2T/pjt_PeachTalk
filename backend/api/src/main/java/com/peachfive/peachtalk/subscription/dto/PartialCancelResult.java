package com.peachfive.peachtalk.subscription.dto;

import java.time.OffsetDateTime;

// 부분 취소 성공 결과 (S15P31C109-385)
// transactionKey: 채널이 이 취소에 붙인 거래 키 (payment_refunds.provider_transaction_key)
// cancelAmount: 실제로 취소된 금액
// canceledAt: 채널에서 취소가 끝난 시각
public record PartialCancelResult(String transactionKey, int cancelAmount, OffsetDateTime canceledAt) {
}
