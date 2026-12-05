package com.peachfive.peachtalk.subscription.dto;

// 빌링키 결제 요청
// orderId: 우리가 만든 주문번호 (payments.order_id). 같은 주문번호는 한 번만 결제된다
// orderName: 카드 명세서·영수증에 보이는 상품 이름 (예: Pro 1개월)
// amount: 주문할 때 서버가 정한 금액 (원)
public record BillingPaymentRequest(String billingKey, String customerKey, String orderId,
                                    String orderName, int amount) {

    // 빌링키 원문이 로그에 찍히지 않도록 가린다
    @Override
    public String toString() {
        return "BillingPaymentRequest[billingKey=****, customerKey=" + customerKey + ", orderId=" + orderId
                + ", orderName=" + orderName + ", amount=" + amount + "]";
    }
}
