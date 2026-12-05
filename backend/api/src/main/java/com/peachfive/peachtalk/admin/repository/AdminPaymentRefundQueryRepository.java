package com.peachfive.peachtalk.admin.repository;

import com.peachfive.peachtalk.subscription.entity.PaymentRefund;
import java.util.Collection;
import java.util.List;
import org.springframework.data.repository.Repository;

// 관리자 결제 현황의 환불 조회 전용 (S15P31C109-387). 조회만 한다
// 결제 기능의 PaymentRefundRepository는 환불 처리·복구용이라 관리자 목록용을 따로 둔다
public interface AdminPaymentRefundQueryRepository extends Repository<PaymentRefund, Long> {

    // 한 쪽에 나온 결제들의 환불을 한 번에 읽는다. 결제 하나에 환불은 최대 하나 (DB UNIQUE)
    List<PaymentRefund> findByPaymentIdIn(Collection<Long> paymentIds);
}
