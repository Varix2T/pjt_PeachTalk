package com.peachfive.peachtalk.subscription.dto;

// 빌링키 발급 결과. BillingKey 엔티티에 그대로 저장한다
// cardCompany: 화면에 보여 줄 카드사 이름 (예: 신한), cardMaskedNumber: 채널이 준 가린 카드 번호 그대로
public record IssuedCard(String billingKey, String cardCompany, String cardMaskedNumber) {

    // 빌링키 원문이 로그에 찍히지 않도록 가린다
    @Override
    public String toString() {
        return "IssuedCard[billingKey=****, cardCompany=" + cardCompany + ", cardMaskedNumber=" + cardMaskedNumber + "]";
    }
}
