package com.peachfive.peachtalk.chat.entity;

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
 * messages 테이블 (V4__create_chat_tables.sql).
 * id는 장기기억(ai 스키마)이 source_message_id로 저장하므로 변경·재사용하지 않는다.
 */
@Entity
@Table(name = "messages")
public class Message {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "conversation_id", nullable = false)
    private Long conversationId;

    @Enumerated(EnumType.STRING)
    @Column(name = "role", nullable = false, length = 20)
    private MessageRole role;

    @Column(name = "text", nullable = false, columnDefinition = "text")
    private String text;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 20)
    private MessageStatus status;

    @Column(name = "created_at", nullable = false)
    private OffsetDateTime createdAt;

    // AI 답변의 캐릭터 표정 (V7). 사용자 메시지·최초 메시지는 null
    @Enumerated(EnumType.STRING)
    @Column(name = "emotion", length = 20)
    private MessageEmotion emotion;

    // 앱이 보낸 메시지 ID (V9). 같은 메시지 재시도를 알아보는 데 쓴다. USER 메시지만 채우고 나머지는 null
    @Column(name = "client_message_id", length = 100)
    private String clientMessageId;

    // 캐릭터 이벤트로 보낸 메시지면 그 이벤트 ID (V24, 418). 링크 버튼·관리자 표시에 쓴다. 나머지는 null
    @Column(name = "character_event_id")
    private Long characterEventId;

    protected Message() {
        // JPA가 사용하는 기본 생성자
    }

    // 앱에서 온 사용자 메시지
    public static Message user(Long conversationId, String text, String clientMessageId) {
        Message message = new Message(conversationId, MessageRole.USER, text);
        message.clientMessageId = clientMessageId;
        return message;
    }

    // 배치가 보내는 캐릭터 이벤트 메시지 (418). 본문은 닉네임을 바꾼 뒤의 것
    public static Message characterEvent(Long conversationId, String text, Long characterEventId) {
        Message message = new Message(conversationId, MessageRole.ASSISTANT, text);
        message.characterEventId = characterEventId;
        return message;
    }

    public Message(Long conversationId, MessageRole role, String text) {
        this(conversationId, role, text, null);
    }

    // 감정이 있는 AI 답변을 저장할 때
    public Message(Long conversationId, MessageRole role, String text, MessageEmotion emotion) {
        this.conversationId = conversationId;
        this.role = role;
        this.text = text;
        this.status = MessageStatus.NORMAL;
        this.createdAt = OffsetDateTime.now();
        this.emotion = emotion;
    }

    // FastAPI가 입력 검사에서 차단했을 때 (차단 판단은 FastAPI, 상태 변경은 Spring)
    public void block() {
        this.status = MessageStatus.BLOCKED;
    }

    public Long getId() {
        return id;
    }

    public Long getConversationId() {
        return conversationId;
    }

    public MessageRole getRole() {
        return role;
    }

    public String getText() {
        return text;
    }

    public MessageStatus getStatus() {
        return status;
    }

    public MessageEmotion getEmotion() {
        return emotion;
    }

    public OffsetDateTime getCreatedAt() {
        return createdAt;
    }

    public String getClientMessageId() {
        return clientMessageId;
    }

    public Long getCharacterEventId() {
        return characterEventId;
    }
}
