package com.peachfive.peachtalk.subscription.dto;

import java.time.OffsetDateTime;

// 주문번호로 조회한 채널의 결제 결과. 통신 실패로 READY에 남은 결제를 확인할 때 쓴다 (S15P31C109-226·233)
// amount: 채널에서 실제로 결제된 금액. 주문 금액과 같은지 확인한다 (FR-SUB-04)
// 승인되지 않은 결제는 providerPaymentKey 외의 승인 정보(approvedAt·카드)가 비어 있을 수 있다
public record PaymentLookup(String providerPaymentKey, Status status, int amount, OffsetDateTime approvedAt,
                            String cardCompany, String cardMaskedNumber) {

    public enum Status {
        APPROVED,      // 결제 완료
        FAILED,        // 승인되지 않음 (거절·중단·만료)
        CANCELED,      // 승인 후 취소됨 (전체·부분)
        IN_PROGRESS    // 아직 처리 중. 결과를 알 수 없으므로 다음에 다시 조회한다
    }

    public boolean isApproved() {
        return status == Status.APPROVED;
    }
}
