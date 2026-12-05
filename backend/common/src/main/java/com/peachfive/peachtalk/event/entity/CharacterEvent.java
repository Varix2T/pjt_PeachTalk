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
 * character_events 테이블 (V24__create_character_events.sql, S15P31C109-418).
 * 관리자가 등록한 캐릭터 이벤트 메시지. 보낼 시각이 되면 배치가 대상 회원을 펼쳐(deliveries) 1건씩 보낸다.
 * 관리자 API(등록·수정·취소)와 배치(발송)가 같이 쓰므로 common에 둔다. 설계: backend/docs/character-event-message.md
 */
@Entity
@Table(name = "character_events")
public class CharacterEvent {

    /** 본문에서 회원 닉네임으로 바꿀 자리 */
    public static final String NICKNAME_PLACEHOLDER = "{닉네임}";

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "character_id", nullable = false)
    private Long characterId;

    @Column(name = "title", nullable = false, length = 100)
    private String title;

    @Column(name = "body", nullable = false, length = 1000)
    private String body;

    // 링크는 주소와 버튼 문구가 함께 있거나 함께 없다 (DB CHECK)
    @Column(name = "link_url", length = 500)
    private String linkUrl;

    @Column(name = "link_label", length = 20)
    private String linkLabel;

    @Column(name = "send_at", nullable = false)
    private OffsetDateTime sendAt;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 20)
    private CharacterEventStatus status;

    @Column(name = "created_at", nullable = false)
    private OffsetDateTime createdAt;

    @Column(name = "updated_at", nullable = false)
    private OffsetDateTime updatedAt;

    protected CharacterEvent() {
        // JPA가 사용하는 기본 생성자
    }

    /** 관리자 등록. 값 검증(길이·https·지금 이후)은 관리자 API가 먼저 한다 */
    public CharacterEvent(Long characterId, String title, String body, String linkUrl, String linkLabel,
                          OffsetDateTime sendAt) {
        this.characterId = characterId;
        this.title = title;
        this.body = body;
        this.linkUrl = linkUrl;
        this.linkLabel = linkLabel;
        this.sendAt = sendAt;
        this.status = CharacterEventStatus.SCHEDULED;
        this.createdAt = OffsetDateTime.now();
        this.updatedAt = this.createdAt;
    }

    /** 관리자 수정. 보내기 시작한 뒤에는 고칠 수 없다 */
    public void update(String title, String body, String linkUrl, String linkLabel, OffsetDateTime sendAt) {
        requireStatus(CharacterEventStatus.SCHEDULED);
        this.title = title;
        this.body = body;
        this.linkUrl = linkUrl;
        this.linkLabel = linkLabel;
        this.sendAt = sendAt;
        this.updatedAt = OffsetDateTime.now();
    }

    /** 관리자 취소, 또는 배치가 펼치려는데 캐릭터가 숨겨져 있을 때 */
    public void cancel() {
        requireStatus(CharacterEventStatus.SCHEDULED);
        this.status = CharacterEventStatus.CANCELED;
        this.updatedAt = OffsetDateTime.now();
    }

    /** 배치: 대상 회원을 deliveries에 펼친 뒤 */
    public void startSending() {
        requireStatus(CharacterEventStatus.SCHEDULED);
        this.status = CharacterEventStatus.SENDING;
        this.updatedAt = OffsetDateTime.now();
    }

    /** 배치: 남은 PENDING이 없을 때 */
    public void finish() {
        requireStatus(CharacterEventStatus.SENDING);
        this.status = CharacterEventStatus.DONE;
        this.updatedAt = OffsetDateTime.now();
    }

    /** 회원 한 명에게 보낼 본문. {닉네임}을 모두 바꾼다 */
    public String bodyFor(String nickname) {
        return body.replace(NICKNAME_PLACEHOLDER, nickname == null ? "" : nickname);
    }

    public boolean isScheduled() {
        return status == CharacterEventStatus.SCHEDULED;
    }

    // 상태를 건너뛰는 버그를 바로 드러내기 위한 방어. 관리자 API는 이 전에 상태를 보고 409로 답한다
    private void requireStatus(CharacterEventStatus expected) {
        if (status != expected) {
            throw new IllegalStateException(
                    expected + " 이벤트만 바꿀 수 있습니다: id=" + id + ", status=" + status);
        }
    }

    public Long getId() {
        return id;
    }

    public Long getCharacterId() {
        return characterId;
    }

    public String getTitle() {
        return title;
    }

    public String getBody() {
        return body;
    }

    public String getLinkUrl() {
        return linkUrl;
    }

    public String getLinkLabel() {
        return linkLabel;
    }

    public OffsetDateTime getSendAt() {
        return sendAt;
    }

    public CharacterEventStatus getStatus() {
        return status;
    }

    public OffsetDateTime getCreatedAt() {
        return createdAt;
    }

    public OffsetDateTime getUpdatedAt() {
        return updatedAt;
    }
}
