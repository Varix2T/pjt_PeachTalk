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
 * member_consents 테이블 (V1__create_member_tables.sql).
 * 약관 동의 이력. 약관 버전이 바뀌면 새 행이 쌓인다.
 */
@Entity
@Table(name = "member_consents")
public class MemberConsent {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "member_id", nullable = false)
    private Long memberId;

    @Enumerated(EnumType.STRING)
    @Column(name = "terms_type", nullable = false, length = 30)
    private TermsType termsType;

    @Column(name = "terms_version", nullable = false, length = 20)
    private String termsVersion;

    @Column(name = "agreed_at", nullable = false)
    private OffsetDateTime agreedAt;

    protected MemberConsent() {
        // JPA가 사용하는 기본 생성자
    }

    public MemberConsent(Long memberId, TermsType termsType, String termsVersion) {
        this.memberId = memberId;
        this.termsType = termsType;
        this.termsVersion = termsVersion;
        this.agreedAt = OffsetDateTime.now();
    }

    public Long getId() { return id; }
    public Long getMemberId() { return memberId; }
    public TermsType getTermsType() { return termsType; }
    public String getTermsVersion() { return termsVersion; }
    public OffsetDateTime getAgreedAt() { return agreedAt; }
}
