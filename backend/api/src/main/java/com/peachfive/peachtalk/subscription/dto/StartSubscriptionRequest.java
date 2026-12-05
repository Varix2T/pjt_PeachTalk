package com.peachfive.peachtalk.subscription.dto;

import jakarta.validation.constraints.NotBlank;

// SUB-4 구독 시작 요청. 둘 중 하나로 보낸다
// - 새 카드:   { orderId, customerKey, authKey }  ← 토스 카드 등록창이 돌려준 authKey
// - 저장 카드: { orderId, cardId }
// 둘 다 보내거나 둘 다 없으면 서비스에서 400
public record StartSubscriptionRequest(
        @NotBlank(message = "주문 정보가 없습니다.")
        String orderId,
        String customerKey,
        String authKey,
        Long cardId
) {

    public boolean hasNewCard() {
        return authKey != null && !authKey.isBlank();
    }

    public boolean hasSavedCard() {
        return cardId != null;
    }

    // authKey는 한 번 쓰면 끝나는 값이지만 로그에 남기지 않는다
    @Override
    public String toString() {
        return "StartSubscriptionRequest[orderId=" + orderId + ", newCard=" + hasNewCard() + ", cardId=" + cardId + "]";
    }
}
