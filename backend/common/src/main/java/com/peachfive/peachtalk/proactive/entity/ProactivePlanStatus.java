package com.peachfive.peachtalk.proactive.entity;

/** proactive_plans.status (V13). 스캔 잡은 PLANNED만 만들고, 나머지는 발송 잡(279)이 바꾼다 */
public enum ProactivePlanStatus {
    PLANNED,
    SENT,
    SKIPPED,
    CANCELED
}
