package com.peachfive.peachtalk.admin.dto;

import java.time.OffsetDateTime;

// 관리자가 보는 회원의 대화방 한 개 (GET /api/admin/members/{memberId}/conversations, S15P31C109-341)
// messageCount는 차단된 메시지도 센다. lastMessageAt은 메시지가 없으면 null
public record AdminConversationSummaryResponse(
        Long id,
        Long characterId,
        String characterName,
        long messageCount,
        OffsetDateTime lastMessageAt,
        OffsetDateTime createdAt) {
}
