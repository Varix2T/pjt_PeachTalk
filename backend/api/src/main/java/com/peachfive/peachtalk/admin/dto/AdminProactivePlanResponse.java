package com.peachfive.peachtalk.admin.dto;

import java.time.OffsetDateTime;

// 관리자가 보는 선제발화 계획 한 건 (GET /api/admin/proactive-plans, S15P31C109-362)
// triggerType: IDLE(대화가 끊긴 뒤 시간 경과) / SCHEDULE(사용자가 말한 일정)
// status: PLANNED(보낼 예정) / SENT(보냄) / SKIPPED(건너뜀) / CANCELED(취소)
// sendAt: 보내기로 계획한 시각. sentAt: 실제로 메시지를 저장한 시각 (SENT일 때만, 아니면 null)
// sentMessageId·messagePreview: 보낸 메시지와 그 앞부분 100자 (SENT일 때만)
// replied: 보낸 뒤 사용자가 답했는지
// 건너뜀·취소의 이유는 테이블에 저장하지 않아 내보내지 못한다
public record AdminProactivePlanResponse(
        Long id,
        Long conversationId,
        Long memberId,
        String memberEmail,
        String memberNickname,
        Long characterId,
        String characterName,
        String triggerType,
        String status,
        OffsetDateTime sendAt,
        OffsetDateTime sentAt,
        Long sentMessageId,
        String messagePreview,
        boolean replied,
        OffsetDateTime createdAt) {
}
