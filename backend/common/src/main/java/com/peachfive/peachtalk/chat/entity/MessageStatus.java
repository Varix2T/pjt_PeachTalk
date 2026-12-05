package com.peachfive.peachtalk.chat.entity;

/** 메시지 상태. DB의 messages.status 값과 이름이 같다 */
public enum MessageStatus {
    NORMAL,     // 정상
    BLOCKED     // 가드레일이 차단함 (FastAPI 판단, Spring이 상태 변경)
}
