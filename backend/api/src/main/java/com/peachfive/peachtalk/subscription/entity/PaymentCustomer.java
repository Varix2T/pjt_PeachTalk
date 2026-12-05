package com.peachfive.peachtalk.subscription.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.PostLoad;
import jakarta.persistence.PostPersist;
import jakarta.persistence.Table;
import jakarta.persistence.Transient;
import java.util.UUID;
import org.springframework.data.domain.Persistable;

/**
 * payment_customers 테이블 (V6__add_billing_tables.sql).
 * 토스 구매자 키(customerKey). 회원마다 하나, 한 번 정하면 바꾸지 않는다.
 * 같은 회원의 모든 카드 등록·갱신 결제에 같은 값을 쓴다.
 *
 * PK가 member_id라 ID를 직접 넣는다. Persistable로 "새 행"임을 알려서
 * save()가 기존 행을 덮어쓰지(merge) 않고 INSERT 하도록 한다 → 같은 회원 두 번 저장 시 PK 충돌로 실패
 */
@Entity
@Table(name = "payment_customers")
public class PaymentCustomer implements Persistable<Long> {

    @Id
    @Column(name = "member_id")
    private Long memberId;

    @Column(name = "customer_key", nullable = false, length = 64)
    private String customerKey;   // 추측할 수 없는 값. 회원 ID를 그대로 쓰지 않는다

    @Transient
    private boolean isNew = true;

    protected PaymentCustomer() {
        // JPA가 사용하는 기본 생성자
    }

    public PaymentCustomer(Long memberId, String customerKey) {
        this.memberId = memberId;
        this.customerKey = customerKey;
    }

    // 새 구매자 키 발급. 토스 customerKey 규칙(영문·숫자·-, 2~50자)에 맞는 UUID
    public static PaymentCustomer issue(Long memberId) {
        return new PaymentCustomer(memberId, UUID.randomUUID().toString());
    }

    // DB에서 읽었거나 저장한 뒤에는 새 행이 아니다
    @PostLoad
    @PostPersist
    void markNotNew() {
        this.isNew = false;
    }

    @Override
    public Long getId() { return memberId; }

    @Override
    public boolean isNew() { return isNew; }

    public Long getMemberId() { return memberId; }
    public String getCustomerKey() { return customerKey; }
}
