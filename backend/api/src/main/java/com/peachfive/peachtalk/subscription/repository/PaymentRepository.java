package com.peachfive.peachtalk.subscription.repository;

import com.peachfive.peachtalk.subscription.entity.Payment;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Slice;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface PaymentRepository extends JpaRepository<Payment, Long> {

    // 승인 확인 시 서버가 만든 주문번호로 결제를 찾는다
    Optional<Payment> findByOrderId(String orderId);

    // PAY-2 내 결제 내역 (S15P31C109-232): 승인된 결제만, 승인 시각 최신순
    // READY·FAILED와 시스템이 취소한 결제(CANCELED, 233)는 빼고 보여 준다
    // Slice라 전체 개수는 세지 않고 size+1건을 읽어 다음 페이지가 있는지만 안다
    @Query("""
            SELECT p FROM Payment p
            WHERE p.memberId = :memberId
              AND p.status = com.peachfive.peachtalk.subscription.entity.PaymentStatus.APPROVED
            ORDER BY p.approvedAt DESC, p.id DESC
            """)
    Slice<Payment> findApprovedByMemberId(@Param("memberId") Long memberId, Pageable pageable);

    // 계약·회차의 진행 중(READY)이거나 성공한(APPROVED) 결제. 많아야 하나 (DB 부분 UNIQUE)
    // 자동 갱신: 없으면 새로 결제, READY면 토스 결제 조회로 결과 확인, APPROVED면 이미 결제됨
    @Query("""
            SELECT p FROM Payment p
            WHERE p.autoRenewalId = :autoRenewalId
              AND p.periodNo = :periodNo
              AND p.status IN (com.peachfive.peachtalk.subscription.entity.PaymentStatus.READY,
                               com.peachfive.peachtalk.subscription.entity.PaymentStatus.APPROVED)
            """)
    Optional<Payment> findActiveForPeriod(@Param("autoRenewalId") Long autoRenewalId,
                                          @Param("periodNo") int periodNo);

    // 첫 결제 복구 대상 (S15P31C109-233): cutoff보다 먼저 만든 READY 첫 결제 주문의 ID, 오래된 순
    // ID만 읽고 한 건씩 잠근 뒤 다시 읽어 처리한다 (자동 갱신 findDueIds와 같은 방식)
    // 인덱스 ix_payments_ready_first_created (V12)
    @Query("""
            SELECT p.id FROM Payment p
            WHERE p.status = com.peachfive.peachtalk.subscription.entity.PaymentStatus.READY
              AND p.periodNo = 1
              AND p.createdAt < :cutoff
            ORDER BY p.createdAt, p.id
            """)
    List<Long> findStaleFirstPaymentIds(@Param("cutoff") OffsetDateTime cutoff);
}
