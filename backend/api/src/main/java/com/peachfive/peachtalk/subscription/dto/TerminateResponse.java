package com.peachfive.peachtalk.subscription.dto;

import com.peachfive.peachtalk.subscription.entity.PaymentRefundStatus;

/**
 * SUB-6 POST /api/subscriptions/me/terminate 응답 (S15P31C109-385).
 *
 * subscription: 해지 뒤 내 구독 (SUB-2와 같은 모양. 바로 FREE)
 * refund: 남은 기간 환불. 환불액이 0원이면 null
 *   status DONE(환불 완료) / REQUESTED(처리 중: 토스 응답을 못 받음, 서버가 다시 요청) / FAILED(토스가 거절, 관리자가 처리)
 *   토스 쪽 실패는 오류 응답이 아니라 이 값으로 알린다 (계약은 이미 끝났다)
 */
public record TerminateResponse(MySubscriptionResponse subscription, Refund refund) {

    public record Refund(Long refundId, int amount, PaymentRefundStatus status) {
    }
}
