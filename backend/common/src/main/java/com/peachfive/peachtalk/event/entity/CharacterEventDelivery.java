package com.peachfive.peachtalk.event.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.OffsetDateTime;

/**
 * character_event_deliveries 테이블 (V24__create_character_events.sql, S15P31C109-418).
 * 이벤트를 받을 회원 한 명. 배치가 펼칠 때 PENDING으로 만들고 1건씩 보낸다.
 * 같은 이벤트를 한 회원에게 두 번 보내지 않는다 (ux_character_event_deliveries_event_member).
 */
@Entity
@Table(name = "character_event_deliveries")
public class CharacterEventDelivery {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "event_id", nullable = false)
    private Long eventId;

    @Column(name = "member_id", nullable = false)
    private Long memberId;

    @Column(name = "conversation_id", nullable = false)
    private Long conversationId;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 20)
    private CharacterEventDeliveryStatus status;

    // 잠금 실패(사용자가 대화 중) 횟수. 상한을 넘으면 FAILED
    @Column(name = "attempts", nullable = false)
    private int attempts;

    // SENT일 때 저장한 ASSISTANT 메시지 ID
    @Column(name = "message_id")
    private Long messageId;

    @Column(name = "created_at", nullable = false)
    private OffsetDateTime createdAt;

    @Column(name = "sent_at")
    private OffsetDateTime sentAt;

    protected CharacterEventDelivery() {
        // JPA가 사용하는 기본 생성자
    }

    /** 메시지를 저장한 뒤 */
    public void markSent(Long messageId) {
        requirePending();
        this.status = CharacterEventDeliveryStatus.SENT;
        this.messageId = messageId;
        this.sentAt = OffsetDateTime.now();
    }

    /** 잠금을 못 잡았을 때. 횟수가 상한에 닿으면 FAILED로 끝내고, 아니면 PENDING으로 남아 다음 분에 다시 시도한다 */
    public void recordLockFailure(int maxAttempts) {
        requirePending();
        this.attempts++;
        if (this.attempts >= maxAttempts) {
            this.status = CharacterEventDeliveryStatus.FAILED;
        }
    }

    /** 펼친 뒤 보내기 전에 회원이 탈퇴·이용 제한되었거나 캐릭터가 숨겨졌을 때. 보내지 않고 끝낸다 */
    public void markFailed() {
        requirePending();
        this.status = CharacterEventDeliveryStatus.FAILED;
    }

    // 한 건을 두 번 처리하는 버그를 바로 드러내기 위한 방어
    private void requirePending() {
        if (status != CharacterEventDeliveryStatus.PENDING) {
            throw new IllegalStateException("PENDING 발송만 상태를 바꿀 수 있습니다: id=" + id + ", status=" + status);
        }
    }

    public Long getId() {
        return id;
    }

    public Long getEventId() {
        return eventId;
    }

    public Long getMemberId() {
        return memberId;
    }

    public Long getConversationId() {
        return conversationId;
    }

    public CharacterEventDeliveryStatus getStatus() {
        return status;
    }

    public int getAttempts() {
        return attempts;
    }

    public Long getMessageId() {
        return messageId;
    }

    public OffsetDateTime getCreatedAt() {
        return createdAt;
    }

    public OffsetDateTime getSentAt() {
        return sentAt;
    }
}
