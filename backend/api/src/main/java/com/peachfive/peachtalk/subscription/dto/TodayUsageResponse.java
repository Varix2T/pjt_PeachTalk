package com.peachfive.peachtalk.subscription.dto;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;

/**
 * SUB-3 GET /api/subscriptions/me/usage 응답 (S15P31C109-222).
 *
 * planCode: 지금 플랜 (SUB-2의 planCode와 같은 판단)
 * usageDate: 오늘 날짜 (KST)
 * resetsAt: 다음 날 0시 (+09:00). 이 시각부터 사용량이 0에서 다시 시작한다
 * usages: 지금 플랜에 한도가 있는 종류만 담는다 (plan_limits에 행이 있는 것). 지금은 CHAT만
 *         TTS·선제발화 한도가 마이그레이션으로 추가되면 코드 수정 없이 목록에 나온다
 */
public record TodayUsageResponse(String planCode, LocalDate usageDate, OffsetDateTime resetsAt,
                                 List<Usage> usages) {

    // remaining = max(limit − used, 0). 플랜이 내려간 날은 used가 limit보다 클 수 있다
    public record Usage(String usageType, int limit, int used, int remaining) {
    }
}
