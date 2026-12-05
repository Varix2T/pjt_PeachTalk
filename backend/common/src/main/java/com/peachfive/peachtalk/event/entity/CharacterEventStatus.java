package com.peachfive.peachtalk.event.entity;

/** character_events.status (V24). 관리자 API는 SCHEDULED·CANCELED만, 배치 발송 잡이 SENDING·DONE·CANCELED(숨김)로 바꾼다 */
public enum CharacterEventStatus {
    SCHEDULED,
    SENDING,
    DONE,
    CANCELED
}
