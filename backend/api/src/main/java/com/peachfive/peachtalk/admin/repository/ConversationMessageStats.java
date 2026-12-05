package com.peachfive.peachtalk.admin.repository;

import java.time.OffsetDateTime;

// 대화방 하나의 메시지 수와 마지막 메시지 시각 (AdminConversationQueryRepository.findMessageStats의 결과 한 줄)
// 메시지가 하나도 없는 대화방은 결과에 나오지 않는다
public record ConversationMessageStats(Long conversationId, Long messageCount, OffsetDateTime lastMessageAt) {
}
