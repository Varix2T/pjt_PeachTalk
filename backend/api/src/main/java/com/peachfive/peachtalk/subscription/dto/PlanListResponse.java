package com.peachfive.peachtalk.subscription.dto;

import java.util.List;

// SUB-1 GET /api/plans 응답. 판매 중인 플랜을 가격 오름차순으로
public record PlanListResponse(List<PlanResponse> plans) {
}
