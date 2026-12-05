package com.peachfive.peachtalk.subscription.service;

import com.peachfive.peachtalk.subscription.dto.ApprovedPayment;
import com.peachfive.peachtalk.subscription.dto.BillingPaymentRequest;
import com.peachfive.peachtalk.subscription.dto.IssuedCard;
import com.peachfive.peachtalk.subscription.dto.PartialCancelRequest;
import com.peachfive.peachtalk.subscription.dto.PartialCancelResult;
import com.peachfive.peachtalk.subscription.dto.PaymentLookup;
import java.util.Optional;

/**
 * 결제 채널 연결부 (FR-SUB-03, S15P31C109-223).
 * 카드 등록(빌링키 발급), 빌링키 결제, 주문번호 조회, 결제 취소(전액·부분), 빌링키 삭제를 채널과 상관없이 같은 방식으로 다룬다.
 * 구현체는 설정 peachtalk.payment.gateway 값으로 하나만 등록된다 (fake: FakePaymentGateway, toss: TossPaymentGateway).
 * 스토어 인앱결제 같은 채널을 추가할 때는 이 인터페이스의 구현만 더한다.
 *
 * 실패는 두 가지 예외로만 알린다.
 * - PaymentDeclinedException: 카드사가 거절함. 다시 시도해도 같은 카드로는 안 된다 (402 PAYMENT_FAILED)
 * - PaymentGatewayUnavailableException: 통신 실패·시간 초과처럼 결과를 모름 (502 PG_UNAVAILABLE).
 *   결제라면 실제로는 승인됐을 수도 있으므로, 부른 쪽이 나중에 findPaymentByOrderId로 확인한다
 * 결제 취소만 거절을 PaymentCancelRejectedException으로 따로 알린다 (카드 거절과 의미가 달라 402로 내보내지 않는다)
 *
 * 빌링키 원문은 카드 결제 권한이다. 구현체는 빌링키·시크릿 키를 로그와 예외 메시지에 남기지 않는다.
 */
public interface PaymentGateway {

    // Payment.provider에 저장하는 채널 이름 (예: TOSS)
    String providerName();

    // 카드 등록창이 돌려준 authKey로 빌링키를 발급받는다
    IssuedCard issueBillingKey(String customerKey, String authKey);

    // 빌링키로 결제한다. 같은 orderId로 다시 불러도 두 번 결제되지 않아야 한다
    ApprovedPayment payWithBillingKey(BillingPaymentRequest request);

    // 주문번호로 결제 결과를 조회한다. 채널에 결제 기록이 없으면 빈 값
    Optional<PaymentLookup> findPaymentByOrderId(String orderId);

    // 승인된 결제를 전액 취소한다 (S15P31C109-233: 중복 결제, 결제 확인 전 탈퇴·이용 제한 회원)
    // 사용자가 요청하는 환불(즉시 해지는 아래 cancelPartially)이 아니라, 결과를 늦게 확인한 결제를 시스템이 되돌릴 때만 쓴다
    // 부분 취소한 결제에는 쓰지 않는다: 남은 금액을 전액 취소하면 토스가 PARTIAL_CANCELED로 답해 결과 모름이 된다
    // orderId: 같은 주문의 취소 재요청이 두 번 처리되지 않게 하는 멱등키와 로그에 쓴다
    // 이미 취소된 결제여도 성공으로 본다. 취소할 수 없는 결제면 PaymentCancelRejectedException
    void cancelPayment(String providerPaymentKey, String orderId, String reason);

    // 승인된 결제의 일부 금액을 취소한다 (S15P31C109-385: 즉시 해지 때 남은 기간 환불)
    // 같은 idempotencyKey로 다시 부르면 두 번 취소되지 않고 첫 결과를 돌려준다
    // 취소할 수 없는 결제·금액이면 PaymentCancelRejectedException (이미 전액 취소된 결제도 여기에 해당: 우리 환불인지 알 수 없다)
    // 결과를 모르면 PaymentGatewayUnavailableException → 부른 쪽이 같은 키로 다시 요청한다
    PartialCancelResult cancelPartially(PartialCancelRequest request);

    // 빌링키를 채널에서 지운다. 이미 지워진 빌링키여도 성공으로 본다
    void deleteBillingKey(String billingKey);
}
