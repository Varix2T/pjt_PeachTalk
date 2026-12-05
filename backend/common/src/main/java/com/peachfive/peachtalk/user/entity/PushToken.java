package com.peachfive.peachtalk.user.entity;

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
 * push_tokens 테이블 (V16__add_push_tokens.sql). 앱이 FCM에서 받아 서버에 신고한 기기 토큰.
 * 회원당 여러 기기, 토큰은 한 회원에만 속한다 (ux_push_tokens_token).
 * 메인 API가 등록·삭제하고, 배치 발송 잡이 읽어 푸시를 보내며 죽은 토큰을 지운다 → api·batch가 같이 쓰므로 common에 둔다.
 */
@Entity
@Table(name = "push_tokens")
public class PushToken {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "member_id", nullable = false)
    private Long memberId;

    @Column(name = "token", nullable = false, length = 512)
    private String token;

    @Enumerated(EnumType.STRING)
    @Column(name = "platform", nullable = false, length = 10)
    private PushPlatform platform;

    @Column(name = "created_at", nullable = false)
    private OffsetDateTime createdAt;

    @Column(name = "updated_at", nullable = false)
    private OffsetDateTime updatedAt;

    protected PushToken() {
        // JPA가 사용하는 기본 생성자
    }

    public PushToken(Long memberId, String token, PushPlatform platform) {
        this.memberId = memberId;
        this.token = token;
        this.platform = platform;
        this.createdAt = OffsetDateTime.now();
        this.updatedAt = this.createdAt;
    }

    // 같은 토큰을 다시 등록. 다른 회원이 같은 기기로 로그인했으면 그 회원으로 옮긴다 (이전 회원에게는 더 이상 가지 않는다)
    public void reassign(Long memberId, PushPlatform platform) {
        this.memberId = memberId;
        this.platform = platform;
        this.updatedAt = OffsetDateTime.now();
    }

    public Long getId() { return id; }
    public Long getMemberId() { return memberId; }
    public String getToken() { return token; }
    public PushPlatform getPlatform() { return platform; }
    public OffsetDateTime getCreatedAt() { return createdAt; }
    public OffsetDateTime getUpdatedAt() { return updatedAt; }
}
