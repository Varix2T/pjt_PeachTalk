package com.peachfive.peachtalk.subscription.dto;

import jakarta.validation.constraints.NotBlank;

// PAY-1 결제 주문 생성 요청
public record CreateOrderRequest(
        @NotBlank(message = "플랜을 선택해 주세요.")
        String planCode
) {
}
