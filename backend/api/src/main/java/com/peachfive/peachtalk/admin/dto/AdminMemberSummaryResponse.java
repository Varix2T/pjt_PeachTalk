package com.peachfive.peachtalk.admin.dto;

import com.peachfive.peachtalk.user.entity.Member;
import java.time.OffsetDateTime;

// 관리자 회원 목록의 한 줄 (GET /api/admin/members, S15P31C109-340)
// 비밀번호 해시는 어떤 관리자 응답에도 넣지 않는다
public record AdminMemberSummaryResponse(
        Long id,
        String email,
        String nickname,
        String role,
        String status,
        OffsetDateTime createdAt,
        OffsetDateTime withdrawnAt) {

    public static AdminMemberSummaryResponse from(Member member) {
        return new AdminMemberSummaryResponse(
                member.getId(),
                AdminEmailMask.mask(member.getEmail()),
                member.getNickname(),
                member.getRole().name(),
                member.getStatus().name(),
                member.getCreatedAt(),
                member.getWithdrawnAt());
    }
}
