package com.peachfive.peachtalk.subscription.repository;

import com.peachfive.peachtalk.subscription.entity.PaymentRefund;
import java.util.Collection;
import java.util.List;
import jakarta.persistence.LockModeType;
import java.time.OffsetDateTime;
import java.util.Optional;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

// payment_refunds (S15P31C109-385·386)
public interface PaymentRefundRepository extends JpaRepository<PaymentRefund, Long> {

    // 환불 기록을 잠그고 읽는다 (SELECT ... FOR UPDATE). 결과 반영(PaymentRefundProcessor)에서 쓴다
    // 즉시 해지 응답과 환불 복구(RefundRecoveryService)가 같은 환불을 동시에 반영해도 하나씩 처리된다. 잠금은 트랜잭션이 끝날 때 풀린다
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT r FROM PaymentRefund r WHERE r.id = :id")
    Optional<PaymentRefund> findByIdForUpdate(@Param("id") Long id);

    // 복구 대상: cutoff보다 먼저 요청됐는데 아직 결과를 모르는(REQUESTED) 환불의 ID, 오래된 순 (S15P31C109-386)
    // 한 번에 읽을 건수는 pageable로 정한다 (호출 예: PageRequest.of(0, 50))
    // V21의 부분 인덱스 ix_payment_refunds_requested (requested_at, status = 'REQUESTED')를 쓴다
    // ID만 읽고, 처리할 때 건마다 잠가 다시 확인한다 (그 사이 즉시 해지 응답이 먼저 반영했을 수 있다)
    @Query("""
            SELECT r.id FROM PaymentRefund r
            WHERE r.status = com.peachfive.peachtalk.subscription.entity.PaymentRefundStatus.REQUESTED
              AND r.requestedAt < :cutoff
            ORDER BY r.requestedAt, r.id
            """)
    List<Long> findStaleRequestedIds(@Param("cutoff") OffsetDateTime cutoff, Pageable pageable);

    // 결제 하나의 환불 (결제당 하나, DB UNIQUE)
    Optional<PaymentRefund> findByPaymentId(Long paymentId);

    // 결제 내역(PAY-2) 한 쪽의 결제들에 붙은 환불을 한 번에 읽는다
    List<PaymentRefund> findByPaymentIdIn(Collection<Long> paymentIds);
}
