package com.peachfive.peachtalk.subscription.entity;

/** 사용량 차감 기록 상태. DB의 usage_charges.status 값과 이름이 같다 */
public enum UsageChargeStatus {
    CHARGED,   // 셌음 (daily_usages에 +1이 들어가 있음)
    REFUNDED   // 셌다가 돌려줌 (+1 −1 = 0)
}
