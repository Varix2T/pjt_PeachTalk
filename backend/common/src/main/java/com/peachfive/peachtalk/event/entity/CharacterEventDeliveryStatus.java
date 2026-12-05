package com.peachfive.peachtalk.event.entity;

/**
 * character_event_deliveries.status (V24). 펼칠 때 PENDING, 메시지를 저장하면 SENT.
 * FAILED: 잠금을 끝내 못 잡았거나, 보내기 전에 회원이 탈퇴·이용 제한되었거나 캐릭터가 숨겨짐
 */
public enum CharacterEventDeliveryStatus {
    PENDING,
    SENT,
    FAILED
}
