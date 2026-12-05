package com.peachfive.peachtalk.proactive.schedule;

/** 일정을 조회할 대화방 하나 (회원 × 캐릭터). ScheduleScanTargetQuery가 DB에서 거른 결과 */
public record ScheduleScanTarget(long conversationId, long memberId, long characterId) {
}
