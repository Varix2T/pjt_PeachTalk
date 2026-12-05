package com.peachfive.peachtalk.admin.dto;

import com.peachfive.peachtalk.user.entity.Member;
import java.time.LocalDate;
import java.time.OffsetDateTime;

// 관리자 회원 상세 (GET /api/admin/members/{id}, PATCH .../status, S15P31C109-340)
// planCode는 지금 쓰고 있는 플랜 (SubscriptionService.getCurrentPlanCode와 같은 기준)
// 비밀번호 해시·이미지 키는 넣지 않는다
public record AdminMemberDetailResponse(
        Long id,
        String email,
        String nickname,
        LocalDate birthday,
        String statusMessage,
        String role,
        String status,
        String planCode,
        boolean pushEnabled,
        boolean proactiveEnabled,
        OffsetDateTime createdAt,
        OffsetDateTime updatedAt,
        OffsetDateTime withdrawnAt,
        String withdrawalReason) {

    public static AdminMemberDetailResponse of(Member member, String planCode) {
        return new AdminMemberDetailResponse(
                member.getId(),
                AdminEmailMask.mask(member.getEmail()),
                member.getNickname(),
                member.getBirthday(),
                member.getStatusMessage(),
                member.getRole().name(),
                member.getStatus().name(),
                planCode,
                member.isPushEnabled(),
                member.isProactiveEnabled(),
                member.getCreatedAt(),
                member.getUpdatedAt(),
                member.getWithdrawnAt(),
                member.getWithdrawalReason());
    }
}
