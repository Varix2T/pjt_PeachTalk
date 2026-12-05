package com.peachfive.peachtalk.subscription.entity;

/** 하루 사용량 종류. DB의 daily_usages.usage_type 값과 이름이 같다 */
public enum UsageType {
    CHAT(LimitType.CHAT_DAILY),
    TTS(LimitType.TTS_DAILY),
    PROACTIVE(LimitType.PROACTIVE_DAILY);

    // 이 사용량에 적용하는 플랜 한도 종류 (plan_limits.limit_type)
    // 사용량은 CHAT, 한도는 CHAT_DAILY처럼 이름이 달라서 여기서 짝을 정한다 (S15P31C109-222)
    private final LimitType limitType;

    UsageType(LimitType limitType) {
        this.limitType = limitType;
    }

    public LimitType limitType() {
        return limitType;
    }
}
