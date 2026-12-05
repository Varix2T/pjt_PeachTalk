package com.peachfive.peachtalk.chat.entity;

/** 메시지를 보낸 쪽. DB의 messages.role 값과 이름이 같다 */
public enum MessageRole {
    USER,       // 사용자
    ASSISTANT   // AI 캐릭터
}
