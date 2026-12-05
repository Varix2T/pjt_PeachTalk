package com.peachfive.peachtalk.admin.dto;

import java.util.List;

// 관리자 회원 목록 응답 (GET /api/admin/members, S15P31C109-340)
// page: 0부터, size: 요청한 크기, totalElements: 조건에 맞는 전체 회원 수 (화면이 쪽 번호를 그리는 데 쓴다)
// 앱의 결제 내역(PaymentHistoryResponse)은 hasNext만 주지만, 관리자 표는 쪽 번호가 필요해 전체 수를 센다
public record AdminMemberPageResponse(
        List<AdminMemberSummaryResponse> items,
        int page,
        int size,
        long totalElements) {
}
