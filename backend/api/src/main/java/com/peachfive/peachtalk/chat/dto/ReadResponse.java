package com.peachfive.peachtalk.chat.dto;

// 읽음 처리 후 남은 안 읽은 메시지 수
public record ReadResponse(
        long unreadCount
) {
}
