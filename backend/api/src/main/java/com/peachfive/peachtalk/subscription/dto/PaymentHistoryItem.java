package com.peachfive.peachtalk.subscription.dto;

import com.peachfive.peachtalk.subscription.entity.PaymentRefundStatus;
import java.time.OffsetDateTime;

// PAY-2 내 결제 내역의 결제 한 건
// orderName: 피치톡 Pro 1개월 (DB 컬럼이 아니라 플랜 이름으로 만든다. 주문·결제 요청과 같은 이름)
// type: FIRST(첫 결제, 회차 1) / RENEWAL(자동 갱신 결제, 회차 2 이상)
// card: 결제할 때 쓴 카드 (결제 시점 값을 복사해 둔 것이라 카드를 지워도 남는다). 카드 정보가 없으면 null
//       저장 카드와 연결된 값이 아니므로 cardId는 없다
// refundStatus: 즉시 해지 환불 상태 (S15P31C109-385). null(환불 없음) / REQUESTED(처리 중) / DONE(완료) / FAILED(실패)
//               금액은 주지 않는다. 부분 환불해도 결제는 승인 상태라 목록에서 빠지지 않는다
public record PaymentHistoryItem(Long paymentId, String orderName, String planCode, int amount, String type,
                                 OffsetDateTime approvedAt, Card card, PaymentRefundStatus refundStatus) {

    public static final String TYPE_FIRST = "FIRST";
    public static final String TYPE_RENEWAL = "RENEWAL";

    public record Card(String company, String maskedNumber) {
    }
}
