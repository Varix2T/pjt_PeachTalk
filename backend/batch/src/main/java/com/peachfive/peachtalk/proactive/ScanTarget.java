package com.peachfive.peachtalk.proactive;

import java.time.OffsetDateTime;

/**
 * 스캔 잡의 Reader가 내놓는 한 건. DB가 조건으로 거른 대화방 하나와, 보낼 시각 계산에 필요한 값.
 *
 * @param lastMessageAt 마지막 메시지 시각
 * @param lastPlanAt    마지막 선제발화 계획의 send_at. 없으면 null
 * @param minHours      캐릭터의 N (proactive_min_hours)
 * @param maxHours      캐릭터의 M (proactive_max_hours)
 * @param noReplyStreak 마지막 사용자 메시지 이후 SENT인데 답이 없는 계획 수 (연속 무응답)
 */
public record ScanTarget(long conversationId, long memberId, long characterId,
                         OffsetDateTime lastMessageAt, OffsetDateTime lastPlanAt,
                         int minHours, int maxHours, int noReplyStreak) {
}
