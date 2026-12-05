package com.peachfive.peachtalk.subscription.dto;

import java.time.OffsetDateTime;

// 빌링키 결제 승인 결과. Payment.approve(...)에 넘긴다
// providerPaymentKey: 채널의 결제 키 (토스 paymentKey). 취소·조회에 쓴다
// cardCompany·cardMaskedNumber: 결제에 쓴 카드 (결제 시점 값으로 결제 내역에 남긴다)
public record ApprovedPayment(String providerPaymentKey, OffsetDateTime approvedAt,
                              String cardCompany, String cardMaskedNumber) {
}
