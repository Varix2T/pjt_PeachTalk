package com.peachfive.peachtalk.admin.dto;

import java.util.List;

// 관리자 메시지 목록 응답 (GET /api/admin/conversations/{conversationId}/messages, S15P31C109-341)
// items는 최신 메시지가 먼저다 (page 0이 가장 최근). totalElements는 그 대화방의 전체 메시지 수
// conversation: 화면 제목에 쓸 대화방 정보 (누구와 어느 캐릭터의 대화인지)
public record AdminMessagePageResponse(
        ConversationInfo conversation,
        List<AdminMessageResponse> items,
        int page,
        int size,
        long totalElements) {

    public record ConversationInfo(
            Long id,
            Long memberId,
            String memberNickname,
            Long characterId,
            String characterName) {
    }
}
