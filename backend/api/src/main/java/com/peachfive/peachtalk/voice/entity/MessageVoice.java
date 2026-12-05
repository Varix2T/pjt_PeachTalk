package com.peachfive.peachtalk.voice.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.OffsetDateTime;

/**
 * message_voices 테이블 (V17__add_tts_voice.sql, S15P31C109-314·315).
 * AI 답변 하나에 음성 하나. 같은 답변은 한 번만 합성하고, 다시 들을 때는 저장된 파일을 쓴다.
 *
 * 상태 변화: (없음) → GENERATING → READY
 *                              └→ FAILED → GENERATING (다시 요청) …
 * GENERATING이 기준 시간보다 오래되면(서버 재시작 등) 실패로 보고 다시 요청할 수 있다.
 *
 * 상태는 이 엔티티로 바꾸지 않고 MessageVoiceRepository의 조건부 SQL 한 문장으로 바꾼다.
 * 동시 요청이 와도 조건을 만족한 요청 하나만 바뀌게 하기 위해서다. 이 엔티티는 읽기용이다.
 */
@Entity
@Table(name = "message_voices")
public class MessageVoice {

    @Id
    @Column(name = "message_id")
    private Long messageId;   // messages.id (ASSISTANT 메시지). 연관관계 매핑 없이 ID만 둔다

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 20)
    private VoiceStatus status;

    @Column(name = "voice_id", nullable = false, length = 50)
    private String voiceId;   // 합성에 쓴 캐릭터 음성 ID. 캐릭터 설정이 바뀌어도 어떤 목소리로 만들었는지 남긴다

    @Column(name = "storage_key", length = 512)
    private String storageKey;   // S3 키 chat-audio/{characterId}/{messageId}.wav. READY일 때만

    @Column(name = "requested_at", nullable = false)
    private OffsetDateTime requestedAt;   // 마지막 합성 요청 시각. 오래된 GENERATING 판단·합성 결과 반영 확인에 쓴다

    protected MessageVoice() {
        // JPA가 사용하는 기본 생성자
    }

    public boolean isReady() {
        return status == VoiceStatus.READY;
    }

    // 합성 중인데 기준 시각(staleBefore)보다 먼저 요청됐으면 멈춘 것으로 본다
    public boolean isStale(OffsetDateTime staleBefore) {
        return status == VoiceStatus.GENERATING && requestedAt.isBefore(staleBefore);
    }

    public Long getMessageId() { return messageId; }
    public VoiceStatus getStatus() { return status; }
    public String getVoiceId() { return voiceId; }
    public String getStorageKey() { return storageKey; }
    public OffsetDateTime getRequestedAt() { return requestedAt; }
}
