package com.peachfive.peachtalk.subscription.dto;

// PAY-1 결제 주문 생성 응답
// 앱은 customerKey로 토스 카드 등록창을 열고, orderId로 구독 시작(SUB-4)을 요청한다
// customerKey는 앱이 알아야 하는 값이라 내보내도 된다 (빌링키·시크릿 키와 달리 비밀 값이 아님)
public record CreateOrderResponse(
        String orderId,
        String orderName,
        String planCode,
        int amount,
        String customerKey
) {
}
