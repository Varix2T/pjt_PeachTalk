package com.peachfive.peachtalk.subscription.dto;

import java.time.OffsetDateTime;

/**
 * SUB-7 GET /api/subscriptions/me/terminate/preview 응답 (S15P31C109-385).
 * 지금 즉시 해지(SUB-6)하면 돌려받는 금액. 계산만 하고 DB·결제 채널에는 아무 영향이 없다.
 *
 * planCode: 해지할 계약의 플랜
 * paidAmount: 해지할 이용 기간에 낸 금액
 * periodStartedAt·periodEndsAt: 해지할 이용 기간 (한국 시간). 갱신 대기 중이면 방금 끝난 기간
 * remainingDays·totalDays·refundAmount: RefundCalculator 계산 결과 (남은 일수 = 끝나는 날 − 오늘 − 1)
 * 자정이 지나면 금액이 달라질 수 있다. 실제 환불액은 SUB-6 응답이 기준이다.
 */
public record TerminatePreviewResponse(String planCode, int paidAmount, OffsetDateTime periodStartedAt,
                                       OffsetDateTime periodEndsAt, int remainingDays, int totalDays,
                                       int refundAmount) {
}
