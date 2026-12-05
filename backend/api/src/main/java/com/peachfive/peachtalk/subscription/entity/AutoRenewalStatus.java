package com.peachfive.peachtalk.subscription.entity;

/** 자동 갱신 계약 상태. DB의 auto_renewals.status 값과 이름이 같다 */
public enum AutoRenewalStatus {
    ACTIVE,             // 기간 끝(current_period_end)에 자동 결제
    CANCEL_SCHEDULED,   // 해지함. 기간 끝까지 이용하고 종료 (해지 취소 없음)
    ENDED               // 끝남. 끝난 방식은 AutoRenewalEndType
}
