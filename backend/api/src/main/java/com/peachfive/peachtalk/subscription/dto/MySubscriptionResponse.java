package com.peachfive.peachtalk.subscription.dto;

import java.time.OffsetDateTime;

/**
 * SUB-2 GET /api/subscriptions/me 응답 (S15P31C109-221). 구독 시작(SUB-4) 응답도 같은 모양이다.
 *
 * 값이 오는 곳이 두 가지다.
 * - planCode·startedAt·expiresAt: 지금 쓰고 있는 이용 기간 (subscriptions). 만료 전 유료 기간이 없으면 FREE·null·null
 * - status·autoRenew·nextBillingAt·card: 살아 있는 자동 갱신 계약 (auto_renewals). 계약이 없으면 null·false·null·null
 *
 * renewalPending: 갱신 대기 중 (S15P31C109-299). 기간이 끝났는데 갱신 결제가 아직 반영되지 않은 상태로,
 * 앱은 "갱신 결제 확인 중"으로 보여 준다. 이때
 * - startedAt·expiresAt은 방금 끝난 기간 (expiresAt이 지금보다 이전)
 * - planCode는 기간 끝 후 유예 기간(기본 24시간) 안이면 계약의 유료 플랜, 지나면 FREE
 * - nextBillingAt은 끝난 기간의 끝 (= 결제하려던 시각)
 *
 * status: ACTIVE(다음 결제일에 자동 결제) / CANCEL_SCHEDULED(해지함, 만료일까지 이용) / null(계약 없음)
 */
public record MySubscriptionResponse(String planCode, String status, OffsetDateTime startedAt,
                                     OffsetDateTime expiresAt, boolean autoRenew, OffsetDateTime nextBillingAt,
                                     Card card, boolean renewalPending) {

    // 자동 결제에 쓰는 카드. maskedNumber는 토스가 준 가린 번호 그대로
    public record Card(Long cardId, String company, String maskedNumber) {
    }
}
