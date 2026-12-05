package com.peachfive.peachtalk.admin.dto;

import com.peachfive.peachtalk.event.entity.CharacterEvent;
import java.time.OffsetDateTime;

// 관리자 캐릭터 이벤트 메시지 한 건 (S15P31C109-418)
// status: SCHEDULED(보낼 예정) · SENDING(보내는 중) · DONE(끝) · CANCELED(취소)
// delivery: 받을 회원 수와 상태별 수. 보내기 시작하기 전(SCHEDULED·보내기 전에 CANCELED)에는 모두 0
public record AdminCharacterEventResponse(
        Long id,
        Long characterId,
        String title,
        String body,
        String linkUrl,
        String linkLabel,
        OffsetDateTime sendAt,
        String status,
        Delivery delivery,
        OffsetDateTime createdAt,
        OffsetDateTime updatedAt) {

    public record Delivery(long total, long sent, long pending, long failed) {

        public static final Delivery NONE = new Delivery(0, 0, 0, 0);
    }

    public static AdminCharacterEventResponse of(CharacterEvent event, Delivery delivery) {
        return new AdminCharacterEventResponse(event.getId(), event.getCharacterId(), event.getTitle(),
                event.getBody(), event.getLinkUrl(), event.getLinkLabel(), event.getSendAt(),
                event.getStatus().name(), delivery, event.getCreatedAt(), event.getUpdatedAt());
    }
}
