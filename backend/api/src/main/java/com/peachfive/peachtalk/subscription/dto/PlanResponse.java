package com.peachfive.peachtalk.subscription.dto;

import java.util.Map;

// 플랜 하나 (SUB-1 플랜 목록의 항목)
// limits: 한도 종류(camelCase) → 하루 한도. 예: {"chatDaily": 20}
//         DB plan_limits에 행이 없는 종류는 키가 없다 (그 기능은 이 플랜에서 제공하지 않음)
public record PlanResponse(String planCode, String name, int monthlyPrice, Map<String, Integer> limits) {
}
