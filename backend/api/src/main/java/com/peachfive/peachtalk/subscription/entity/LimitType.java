package com.peachfive.peachtalk.subscription.entity;

/** 플랜별 한도 종류. DB의 plan_limits.limit_type 값과 이름이 같다 */
public enum LimitType {
    CHAT_DAILY,       // 하루 대화 횟수
    TTS_DAILY,        // 하루 음성 합성 횟수
    PROACTIVE_DAILY   // 하루 선제발화 횟수
}
