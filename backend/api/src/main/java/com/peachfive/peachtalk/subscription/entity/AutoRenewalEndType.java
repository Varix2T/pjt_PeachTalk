package com.peachfive.peachtalk.subscription.entity;

/**
 * 계약이 끝난 방식 (기록용). DB의 auto_renewals.end_type 값과 이름이 같다.
 * 결제 실패의 구체적 이유는 payments.failure_code·failure_message에 남는다.
 */
public enum AutoRenewalEndType {
    EXPIRED,          // 해지 후 기간이 끝남
    PAYMENT_FAILED,   // 갱신 결제가 카드 거절로 실패 (재시도 없음)
    WITHDRAWN,        // 회원 탈퇴
    TERMINATED        // 즉시 해지 (남은 기간 환불, S15P31C109-385. V21에서 허용)
}
