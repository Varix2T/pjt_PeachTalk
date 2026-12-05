package com.peachfive.peachtalk.subscription.repository;

import com.peachfive.peachtalk.subscription.entity.PaymentCustomer;
import jakarta.persistence.LockModeType;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

// ID = 회원 ID. findById(memberId)로 회원의 구매자 키를 찾는다
public interface PaymentCustomerRepository extends JpaRepository<PaymentCustomer, Long> {

    // customerKey가 없을 때만 넣는다. 이미 있으면 아무것도 하지 않는다 (넣었으면 1, 이미 있었으면 0)
    // 버튼을 두 번 눌러 주문이 동시에 와도 오류 없이 넘어간다
    // (그냥 INSERT면 두 번째가 PK 중복 오류 → PostgreSQL은 그 트랜잭션 전체를 못 쓰게 되어 500이 난다)
    @Modifying
    @Query(value = """
            INSERT INTO payment_customers (member_id, customer_key)
            VALUES (:memberId, :customerKey)
            ON CONFLICT (member_id) DO NOTHING
            """, nativeQuery = true)
    int insertIfAbsent(@Param("memberId") Long memberId, @Param("customerKey") String customerKey);

    // 회원의 구매자 키를 잠그고 읽는다 (SELECT ... FOR UPDATE)
    // 구독 시작은 이 행을 먼저 잠근다 → 같은 회원의 구독 시작 요청은 한 번에 하나씩 처리된다
    // 잠금은 트랜잭션이 끝날 때 풀린다
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT c FROM PaymentCustomer c WHERE c.memberId = :memberId")
    Optional<PaymentCustomer> findByIdForUpdate(@Param("memberId") Long memberId);
}
