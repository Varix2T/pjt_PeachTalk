package com.peachfive.peachtalk.subscription.dto;

import java.util.List;

// PAY-2 GET /api/payments 응답 (S15P31C109-232). 승인된 결제만 승인 시각 최신순
// page: 0부터, size: 요청한 크기, hasNext: 다음 페이지가 있는지 (전체 개수는 주지 않는다)
// 결제가 없으면 items는 빈 목록
public record PaymentHistoryResponse(List<PaymentHistoryItem> items, int page, int size, boolean hasNext) {
}
