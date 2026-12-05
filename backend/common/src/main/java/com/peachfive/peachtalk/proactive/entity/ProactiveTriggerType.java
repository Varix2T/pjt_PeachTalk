package com.peachfive.peachtalk.proactive.entity;

/** proactive_plans.trigger_type (V13). 왜 말을 거는지. FastAPI 요청의 trigger 힌트로도 쓴다 */
public enum ProactiveTriggerType {
    /** 마지막 대화 뒤 일정 시간 경과 */
    IDLE,
    /** 일정 기반 (321). 사용자가 말한 일정 당일 아침(이른 일정은 전날 저녁)에 말을 건다. schedule_id·schedule_version이 채워진다 */
    SCHEDULE
}
