package com.peachfive.peachtalk.chat.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.OffsetDateTime;

/**
 * conversations 테이블 (V4__create_chat_tables.sql).
 * 회원 × 캐릭터 조합마다 대화방 하나.
 */
@Entity
@Table(name = "conversations")
public class Conversation {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "member_id", nullable = false)
    private Long memberId;

    @Column(name = "character_id", nullable = false)
    private Long characterId;

    @Column(name = "last_read_message_id")
    private Long lastReadMessageId;

    @Column(name = "created_at", nullable = false)
    private OffsetDateTime createdAt;

    protected Conversation() {
        // JPA가 사용하는 기본 생성자
    }

    public Conversation(Long memberId, Long characterId) {
        this.memberId = memberId;
        this.characterId = characterId;
        this.createdAt = OffsetDateTime.now();
    }

    // 어디까지 읽었는지 갱신. 앞으로만 간다 (기기 두 대에서 오래된 화면이 더 작은 ID로 덮어쓰지 않게)
    public void markReadUpTo(Long messageId) {
        if (lastReadMessageId == null || messageId > lastReadMessageId) {
            this.lastReadMessageId = messageId; // @Transactional 안에서, DB에서 꺼낸 걸 바꾸면 JPA 변경감지로 자동으로 DB에 반영 (save() 필요 없음)
        }
    }

    public Long getId() {
        return id;
    }

    public Long getMemberId() {
        return memberId;
    }

    public Long getCharacterId() {
        return characterId;
    }

    public Long getLastReadMessageId() {
        return lastReadMessageId;
    }

    public OffsetDateTime getCreatedAt() {
        return createdAt;
    }
}
