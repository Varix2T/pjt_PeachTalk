package com.peachfive.peachtalk.admin.dto;

import com.peachfive.peachtalk.subscription.entity.Payment;
import com.peachfive.peachtalk.subscription.entity.PaymentRefund;
import com.peachfive.peachtalk.user.entity.Member;
import java.time.OffsetDateTime;

// 관리자가 보는 결제 한 건 (GET /api/admin/payments, S15P31C109-342)
// periodNo: 1이면 첫 결제, 2 이상이면 자동 갱신 결제
// failureCode·failureMessage: 실패·취소 이유 (승인·결제 전이면 null)
// refund: 즉시 해지로 이 결제의 일부를 돌려준 기록 (S15P31C109-387). 없으면 null
// PG 거래 키(providerPaymentKey)와 카드 정보(카드사·가린 번호)는 내보내지 않는다
public record AdminPaymentResponse(
        Long id,
        Long memberId,
        String memberEmail,
        String memberNickname,
        String orderId,
        String provider,
        String planCode,
        int amount,
        String status,
        int periodNo,
        String failureCode,
        String failureMessage,
        OffsetDateTime createdAt,
        OffsetDateTime approvedAt,
        Refund refund) {

    // 환불 한 건. 결제 상태(status)는 환불해도 APPROVED 그대로다 (부분 취소라서)
    // status: REQUESTED(처리 중) · DONE(완료) · FAILED(실패. 자동으로 다시 하지 않으니 관리자가 확인한다)
    // failureCode: 토스가 거절했으면 토스 코드, 14일 동안 결과를 확인하지 못했으면 REFUND_UNCONFIRMED
    // completedAt: 완료·실패한 시각 (처리 중이면 null)
    // 토스 멱등키·거래 키는 내보내지 않는다
    public record Refund(
            String status,
            int amount,
            String failureCode,
            String failureMessage,
            OffsetDateTime requestedAt,
            OffsetDateTime completedAt) {

        static Refund of(PaymentRefund refund) {
            return new Refund(
                    refund.getStatus().name(),
                    refund.getAmount(),
                    refund.getFailureCode(),
                    refund.getFailureMessage(),
                    refund.getRequestedAt(),
                    refund.getCompletedAt());
        }
    }

    // member·refund는 없으면 null
    public static AdminPaymentResponse of(Payment payment, Member member, PaymentRefund refund) {
        return new AdminPaymentResponse(
                payment.getId(),
                payment.getMemberId(),
                member == null ? null : AdminEmailMask.mask(member.getEmail()),
                member == null ? null : member.getNickname(),
                payment.getOrderId(),
                payment.getProvider(),
                payment.getPlanCode(),
                payment.getAmount(),
                payment.getStatus().name(),
                payment.getPeriodNo(),
                payment.getFailureCode(),
                payment.getFailureMessage(),
                payment.getCreatedAt(),
                payment.getApprovedAt(),
                refund == null ? null : Refund.of(refund));
    }
}
