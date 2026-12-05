package com.peachfive.peachtalk.subscription.entity;

/**
 * 환불 상태 (payment_refunds.status, V21). 앱 결제 내역의 refundStatus·SUB-6 응답에도 같은 이름으로 나간다.
 */
public enum PaymentRefundStatus {
    REQUESTED,   // 토스에 부분 취소를 요청했거나 요청하려는 중. 결과를 모르면 RefundRecoveryService가 같은 멱등키로 다시 요청한다
    DONE,        // 토스 부분 취소 완료
    FAILED       // 토스가 거절함(failure_code = 토스 코드), 또는 14일 동안 결과를 확인하지 못해 재시도를 멈춤(REFUND_UNCONFIRMED)
                 // 둘 다 자동으로 다시 하지 않으므로 관리자가 직접 확인한다
}
