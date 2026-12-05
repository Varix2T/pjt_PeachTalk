package com.peachfive.peachtalk.subscription.dto;

// CARD-1 내 카드 목록의 카드 한 장
// inUse: 살아 있는 자동 갱신 계약(ACTIVE·CANCEL_SCHEDULED)이 쓰는 카드. true면 삭제할 수 없다 (CARD-2 409)
// 빌링키는 응답에 넣지 않는다
public record CardResponse(
        Long cardId,
        String company,
        String maskedNumber,
        boolean inUse
) {
}
