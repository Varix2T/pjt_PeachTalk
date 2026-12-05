package com.peachfive.peachtalk.subscription.service;

import com.peachfive.peachtalk.subscription.dto.ApprovedPayment;
import com.peachfive.peachtalk.subscription.dto.BillingPaymentRequest;
import com.peachfive.peachtalk.subscription.dto.IssuedCard;
import com.peachfive.peachtalk.subscription.dto.PartialCancelRequest;
import com.peachfive.peachtalk.subscription.dto.PartialCancelResult;
import com.peachfive.peachtalk.subscription.dto.PaymentLookup;
import com.peachfive.peachtalk.subscription.exception.PaymentCancelRejectedException;
import com.peachfive.peachtalk.subscription.exception.PaymentDeclinedException;
import com.peachfive.peachtalk.subscription.exception.PaymentGatewayUnavailableException;
import java.time.Clock;
import java.time.OffsetDateTime;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

// 토스 없이 개발·테스트할 때 쓰는 가짜 결제 채널. peachtalk.payment.gateway=fake 이거나 값이 없으면 등록된다
// 빌링키·결제는 서버 메모리에만 두므로 재시작하면 사라진다. 결제는 항상 승인되고 카드 정보는 고정값이다
// 테스트에서는 nextCall(...)로 다음 호출 한 번의 결과(거절·통신 실패 등)를 정할 수 있다
@Component
@ConditionalOnProperty(name = "peachtalk.payment.gateway", havingValue = "fake", matchIfMissing = true)
public class FakePaymentGateway implements PaymentGateway {

    public static final String PROVIDER_NAME = "FAKE";
    public static final String CARD_COMPANY = "가짜카드";
    public static final String CARD_MASKED_NUMBER = "12345678****000*";

    // 토스가 실제로 돌려주는 코드와 같게 둔다
    static final String DECLINED_CODE = "REJECT_CARD_PAYMENT";
    static final String DECLINED_MESSAGE = "[가짜] 카드사에서 결제를 거절했습니다.";
    static final String REMOVED_BILLING_KEY_CODE = "ALREADY_REMOVED_BILLING_KEY";
    static final String REMOVED_BILLING_KEY_MESSAGE = "[가짜] 이미 삭제된 빌링키입니다.";
    static final String NOT_CANCELABLE_CODE = "NOT_CANCELABLE_PAYMENT";
    static final String NOT_CANCELABLE_MESSAGE = "[가짜] 취소할 수 없는 결제입니다.";
    static final String NOT_FOUND_PAYMENT_CODE = "NOT_FOUND_PAYMENT";
    static final String NOT_FOUND_PAYMENT_MESSAGE = "[가짜] 존재하지 않는 결제입니다.";
    static final String NOT_CANCELABLE_AMOUNT_CODE = "NOT_CANCELABLE_AMOUNT";
    static final String NOT_CANCELABLE_AMOUNT_MESSAGE = "[가짜] 취소할 수 없는 금액입니다.";
    static final String ALREADY_CANCELED_CODE = "ALREADY_CANCELED_PAYMENT";
    static final String ALREADY_CANCELED_MESSAGE = "[가짜] 이미 취소된 결제입니다.";

    // 다음 호출 한 번의 결과. 테스트가 정하고, 한 번 쓰면 NORMAL로 돌아간다
    public enum NextCall {
        NORMAL,                     // 정상 처리
        DECLINE,                    // 카드 거절 → PaymentDeclinedException (취소에서는 취소 거절 → PaymentCancelRejectedException)
        UNAVAILABLE,                // 통신 실패, 채널에는 아무것도 남지 않음 → PaymentGatewayUnavailableException
        APPROVE_BUT_UNAVAILABLE     // 결제(취소)는 처리됐지만 응답을 못 받음 → 예외를 던지지만 조회하면 처리된 결과가 나온다
    }

    private final Clock clock;
    private final Map<String, String> billingKeys = new ConcurrentHashMap<>();       // 빌링키 → customerKey
    private final Map<String, PaymentLookup> payments = new ConcurrentHashMap<>();   // orderId → 결제 결과
    private final Map<String, PartialCancelResult> partialCancels = new ConcurrentHashMap<>();   // 멱등키 → 부분 취소 결과
    private final Map<String, Integer> canceledAmounts = new ConcurrentHashMap<>();   // 결제 키 → 부분 취소한 금액 합계
    private final AtomicReference<NextCall> nextCall = new AtomicReference<>(NextCall.NORMAL);

    public FakePaymentGateway(Clock clock) {
        this.clock = clock;
    }

    @Override
    public String providerName() {
        return PROVIDER_NAME;
    }

    @Override
    public IssuedCard issueBillingKey(String customerKey, String authKey) {
        NextCall result = takeNextCall();
        if (result == NextCall.DECLINE) {
            throw new PaymentDeclinedException(DECLINED_CODE, DECLINED_MESSAGE);
        }
        if (result != NextCall.NORMAL) {
            throw new PaymentGatewayUnavailableException();
        }
        String billingKey = "fake_bk_" + UUID.randomUUID();
        billingKeys.put(billingKey, customerKey);
        return new IssuedCard(billingKey, CARD_COMPANY, CARD_MASKED_NUMBER);
    }

    @Override
    public ApprovedPayment payWithBillingKey(BillingPaymentRequest request) {
        NextCall result = takeNextCall();
        if (result == NextCall.UNAVAILABLE) {
            throw new PaymentGatewayUnavailableException();
        }
        // 같은 주문번호는 한 번만 결제된다. 이미 결과가 있으면 그대로 돌려준다 (토스 멱등키와 같은 동작)
        PaymentLookup existing = payments.get(request.orderId());
        if (existing != null) {
            return toResult(existing);
        }
        if (result == NextCall.DECLINE) {
            payments.put(request.orderId(), failed(request.amount()));
            throw new PaymentDeclinedException(DECLINED_CODE, DECLINED_MESSAGE);
        }
        if (!request.customerKey().equals(billingKeys.get(request.billingKey()))) {
            // 지웠거나 없는 빌링키. 토스도 지운 빌링키로 결제하면 이 코드로 거절한다
            throw new PaymentDeclinedException(REMOVED_BILLING_KEY_CODE, REMOVED_BILLING_KEY_MESSAGE);
        }
        PaymentLookup approved = new PaymentLookup("fake_pay_" + UUID.randomUUID(), PaymentLookup.Status.APPROVED,
                request.amount(), OffsetDateTime.now(clock), CARD_COMPANY, CARD_MASKED_NUMBER);
        payments.put(request.orderId(), approved);
        if (result == NextCall.APPROVE_BUT_UNAVAILABLE) {
            throw new PaymentGatewayUnavailableException();
        }
        return toApproved(approved);
    }

    @Override
    public Optional<PaymentLookup> findPaymentByOrderId(String orderId) {
        NextCall result = takeNextCall();
        if (result == NextCall.UNAVAILABLE || result == NextCall.APPROVE_BUT_UNAVAILABLE) {
            throw new PaymentGatewayUnavailableException();
        }
        return Optional.ofNullable(payments.get(orderId));
    }

    // 승인된 결제를 CANCELED로 바꾼다. 이미 취소된 결제는 성공 (토스와 같은 동작)
    // 결제 키가 그 주문의 결제와 다르면 없는 결제로 본다
    @Override
    public void cancelPayment(String providerPaymentKey, String orderId, String reason) {
        NextCall result = takeNextCall();
        if (result == NextCall.UNAVAILABLE) {
            throw new PaymentGatewayUnavailableException();
        }
        if (result == NextCall.DECLINE) {
            throw new PaymentCancelRejectedException(NOT_CANCELABLE_CODE, NOT_CANCELABLE_MESSAGE);
        }
        PaymentLookup existing = payments.get(orderId);
        if (existing == null || existing.providerPaymentKey() == null
                || !existing.providerPaymentKey().equals(providerPaymentKey)) {
            throw new PaymentCancelRejectedException(NOT_FOUND_PAYMENT_CODE, NOT_FOUND_PAYMENT_MESSAGE);
        }
        if (existing.status() == PaymentLookup.Status.APPROVED) {
            payments.put(orderId, new PaymentLookup(existing.providerPaymentKey(), PaymentLookup.Status.CANCELED,
                    existing.amount(), existing.approvedAt(), existing.cardCompany(), existing.cardMaskedNumber()));
        } else if (existing.status() != PaymentLookup.Status.CANCELED) {
            throw new PaymentCancelRejectedException(NOT_CANCELABLE_CODE, NOT_CANCELABLE_MESSAGE);
        }
        if (result == NextCall.APPROVE_BUT_UNAVAILABLE) {
            throw new PaymentGatewayUnavailableException();
        }
    }

    // 승인된 결제의 일부를 취소한다. 결제별로 취소한 금액을 쌓아 두고, 남은 금액을 넘으면 거절한다 (토스와 같은 규칙)
    // 같은 멱등키는 첫 결과를 그대로 돌려준다. 이미 전액 취소된 결제는 거절한다
    // 조회(findPaymentByOrderId)의 상태는 바꾸지 않는다: 부분 취소된 결제를 다시 조회하는 흐름이 없다
    @Override
    public PartialCancelResult cancelPartially(PartialCancelRequest request) {
        NextCall result = takeNextCall();
        if (result == NextCall.UNAVAILABLE) {
            throw new PaymentGatewayUnavailableException();
        }
        if (result == NextCall.DECLINE) {
            throw new PaymentCancelRejectedException(NOT_CANCELABLE_CODE, NOT_CANCELABLE_MESSAGE);
        }
        PartialCancelResult done = partialCancels.computeIfAbsent(request.idempotencyKey(), key -> newPartialCancel(request));
        if (result == NextCall.APPROVE_BUT_UNAVAILABLE) {
            throw new PaymentGatewayUnavailableException();
        }
        return done;
    }

    private PartialCancelResult newPartialCancel(PartialCancelRequest request) {
        PaymentLookup payment = payments.values().stream()
                .filter(p -> request.providerPaymentKey().equals(p.providerPaymentKey()))
                .findFirst()
                .orElseThrow(() -> new PaymentCancelRejectedException(NOT_FOUND_PAYMENT_CODE, NOT_FOUND_PAYMENT_MESSAGE));
        if (payment.status() == PaymentLookup.Status.CANCELED) {
            throw new PaymentCancelRejectedException(ALREADY_CANCELED_CODE, ALREADY_CANCELED_MESSAGE);
        }
        if (payment.status() != PaymentLookup.Status.APPROVED) {
            throw new PaymentCancelRejectedException(NOT_CANCELABLE_CODE, NOT_CANCELABLE_MESSAGE);
        }
        int canceled = canceledAmounts.getOrDefault(request.providerPaymentKey(), 0);
        if (request.cancelAmount() > payment.amount() - canceled) {
            throw new PaymentCancelRejectedException(NOT_CANCELABLE_AMOUNT_CODE, NOT_CANCELABLE_AMOUNT_MESSAGE);
        }
        canceledAmounts.put(request.providerPaymentKey(), canceled + request.cancelAmount());
        return new PartialCancelResult("fake_tx_" + UUID.randomUUID(), request.cancelAmount(), OffsetDateTime.now(clock));
    }

    // 테스트용: 이 결제에서 지금까지 부분 취소한 금액 합계
    public int canceledAmount(String providerPaymentKey) {
        return canceledAmounts.getOrDefault(providerPaymentKey, 0);
    }

    @Override
    public void deleteBillingKey(String billingKey) {
        NextCall result = takeNextCall();
        if (result != NextCall.NORMAL) {
            throw new PaymentGatewayUnavailableException();
        }
        billingKeys.remove(billingKey);   // 없는 빌링키여도 성공 (이미 지워진 상태와 같음)
    }

    // 테스트용: 다음 호출 한 번의 결과를 정한다
    public void nextCall(NextCall result) {
        nextCall.set(result);
    }

    // 테스트용: 빌링키가 남아 있는지
    public boolean hasBillingKey(String billingKey) {
        return billingKeys.containsKey(billingKey);
    }

    // 테스트용: 저장한 빌링키·결제와 다음 호출 설정을 모두 지운다
    public void reset() {
        billingKeys.clear();
        payments.clear();
        partialCancels.clear();
        canceledAmounts.clear();
        nextCall.set(NextCall.NORMAL);
    }

    private NextCall takeNextCall() {
        return nextCall.getAndSet(NextCall.NORMAL);
    }

    private PaymentLookup failed(int amount) {
        return new PaymentLookup(null, PaymentLookup.Status.FAILED, amount, null, null, null);
    }

    // 같은 주문번호 재요청: 승인된 결제면 같은 결과, 거절된 결제면 다시 거절
    private ApprovedPayment toResult(PaymentLookup existing) {
        if (existing.isApproved()) {
            return toApproved(existing);
        }
        throw new PaymentDeclinedException(DECLINED_CODE, DECLINED_MESSAGE);
    }

    private ApprovedPayment toApproved(PaymentLookup lookup) {
        return new ApprovedPayment(lookup.providerPaymentKey(), lookup.approvedAt(),
                lookup.cardCompany(), lookup.cardMaskedNumber());
    }
}
