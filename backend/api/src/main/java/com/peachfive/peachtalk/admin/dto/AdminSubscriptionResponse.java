package com.peachfive.peachtalk.admin.dto;

import com.peachfive.peachtalk.subscription.entity.AutoRenewal;
import com.peachfive.peachtalk.user.entity.Member;
import java.time.OffsetDateTime;

// 관리자가 보는 유료 구독 계약 한 건 (GET /api/admin/subscriptions, S15P31C109-342)
// currentPeriodEnd: 현재 기간 끝 = 다음 결제 시각 (해지 예약이면 이용이 끝나는 시각)
// endType: 끝난 이유 (EXPIRED·PAYMENT_FAILED·WITHDRAWN·TERMINATED). 끝나지 않았으면 null
//   TERMINATED: 회원이 즉시 해지함 (남은 기간 환불, S15P31C109-385). 환불 결과는 결제 목록의 refund로 본다 (387)
// 빌링키와 그 ID는 내보내지 않는다
public record AdminSubscriptionResponse(
        Long id,
        Long memberId,
        String memberEmail,
        String memberNickname,
        String planCode,
        String status,
        int currentPeriodNo,
        OffsetDateTime currentPeriodEnd,
        OffsetDateTime startedAt,
        OffsetDateTime canceledAt,
        OffsetDateTime endedAt,
        String endType) {

    // member: 계약의 회원. 외래키라 반드시 있지만, 못 찾으면 이메일·닉네임만 비운다
    public static AdminSubscriptionResponse of(AutoRenewal contract, Member member) {
        return new AdminSubscriptionResponse(
                contract.getId(),
                contract.getMemberId(),
                member == null ? null : AdminEmailMask.mask(member.getEmail()),
                member == null ? null : member.getNickname(),
                contract.getPlanCode(),
                contract.getStatus().name(),
                contract.getCurrentPeriodNo(),
                contract.getCurrentPeriodEnd(),
                contract.getStartedAt(),
                contract.getCanceledAt(),
                contract.getEndedAt(),
                contract.getEndType() == null ? null : contract.getEndType().name());
    }
}
