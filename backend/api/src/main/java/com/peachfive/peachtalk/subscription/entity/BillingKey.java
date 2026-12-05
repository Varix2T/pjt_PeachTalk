package com.peachfive.peachtalk.subscription.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Convert;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

/**
 * billing_keys 테이블 (V6__add_billing_tables.sql). 저장된 카드 한 장.
 * 회원당 여러 장. 계약이 끝나도 남겨서 저장된 카드로 다시 구독할 수 있다.
 * 삭제: 토스 빌링키 삭제가 성공한 뒤 행을 지운다.
 *
 * 빌링키는 DB에 암호문만 저장한다 (BillingKeyConverter). 원문은 토스를 호출할 때만 꺼내 쓰고
 * 응답·로그에 내보내지 않는다. 그래서 toString을 따로 만들지 않는다.
 */
@Entity
@Table(name = "billing_keys")
public class BillingKey {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "member_id", nullable = false)
    private Long memberId;

    @Convert(converter = BillingKeyConverter.class)
    @Column(name = "billing_key_encrypted", nullable = false, length = 512)
    private String billingKey;

    @Column(name = "card_company", length = 50)
    private String cardCompany;          // 표시용 카드사 이름

    @Column(name = "card_masked_number", length = 30)
    private String cardMaskedNumber;     // 토스가 준 가린 카드 번호 그대로

    protected BillingKey() {
        // JPA가 사용하는 기본 생성자
    }

    public BillingKey(Long memberId, String billingKey, String cardCompany, String cardMaskedNumber) {
        this.memberId = memberId;
        this.billingKey = billingKey;
        this.cardCompany = cardCompany;
        this.cardMaskedNumber = cardMaskedNumber;
    }

    public boolean isOwnedBy(Long memberId) {
        return this.memberId.equals(memberId);
    }

    public Long getId() { return id; }
    public Long getMemberId() { return memberId; }
    public String getBillingKey() { return billingKey; }   // 토스 호출용 원문. 응답·로그에 쓰지 말 것
    public String getCardCompany() { return cardCompany; }
    public String getCardMaskedNumber() { return cardMaskedNumber; }
}
