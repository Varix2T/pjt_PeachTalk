package com.peachfive.peachtalk.admin.repository;

import com.peachfive.peachtalk.subscription.entity.Payment;
import com.peachfive.peachtalk.subscription.entity.PaymentRefundStatus;
import com.peachfive.peachtalk.subscription.entity.PaymentStatus;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;

// 관리자 결제 현황 조회 전용 (S15P31C109-342). 조회만 한다
// 결제 기능의 PaymentRepository는 "내 승인 결제"만 보여 주는 조회라 전체·모든 상태용을 따로 둔다
public interface AdminPaymentQueryRepository extends Repository<Payment, Long> {

    // 모든 결제 (주문만 만든 READY, 실패·취소 포함)
    Page<Payment> findAllBy(Pageable pageable);

    Page<Payment> findByStatus(PaymentStatus status, Pageable pageable);

    // 환불이 그 상태인 결제 (S15P31C109-387. 예: 환불 실패만 보기)
    @Query(value = """
            SELECT p FROM Payment p
            WHERE EXISTS (SELECT 1 FROM PaymentRefund r WHERE r.paymentId = p.id AND r.status = :refundStatus)
            """,
            countQuery = """
            SELECT count(p) FROM Payment p
            WHERE EXISTS (SELECT 1 FROM PaymentRefund r WHERE r.paymentId = p.id AND r.status = :refundStatus)
            """)
    Page<Payment> findByRefundStatus(@Param("refundStatus") PaymentRefundStatus refundStatus, Pageable pageable);

    // 결제 상태와 환불 상태를 함께 거른다
    @Query(value = """
            SELECT p FROM Payment p
            WHERE p.status = :status
              AND EXISTS (SELECT 1 FROM PaymentRefund r WHERE r.paymentId = p.id AND r.status = :refundStatus)
            """,
            countQuery = """
            SELECT count(p) FROM Payment p
            WHERE p.status = :status
              AND EXISTS (SELECT 1 FROM PaymentRefund r WHERE r.paymentId = p.id AND r.status = :refundStatus)
            """)
    Page<Payment> findByStatusAndRefundStatus(@Param("status") PaymentStatus status,
                                              @Param("refundStatus") PaymentRefundStatus refundStatus,
                                              Pageable pageable);
}
