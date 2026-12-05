package com.peachfive.peachtalk.admin.dto;

import com.peachfive.peachtalk.user.entity.MemberStatus;
import jakarta.validation.constraints.NotNull;

// 관리자 회원 상태 변경 요청 (PATCH /api/admin/members/{id}/status, S15P31C109-340)
// 고를 수 있는 값은 ACTIVE(해제)·SUSPENDED(이용 제한)뿐이다. WITHDRAWN은 AdminMemberService가 400으로 거절한다
public record AdminMemberStatusRequest(
        @NotNull(message = "바꿀 상태를 보내 주세요.")
        MemberStatus status) {
}
