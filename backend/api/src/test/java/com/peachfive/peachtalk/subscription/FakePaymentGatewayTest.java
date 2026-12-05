package com.peachfive.peachtalk.subscription;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.peachfive.peachtalk.common.exception.ErrorCode;
import com.peachfive.peachtalk.subscription.dto.ApprovedPayment;
import com.peachfive.peachtalk.subscription.dto.BillingPaymentRequest;
import com.peachfive.peachtalk.subscription.dto.IssuedCard;
import com.peachfive.peachtalk.subscription.dto.PartialCancelRequest;
import com.peachfive.peachtalk.subscription.dto.PartialCancelResult;
import com.peachfive.peachtalk.subscription.dto.PaymentLookup;
import com.peachfive.peachtalk.subscription.exception.PaymentCancelRejectedException;
import com.peachfive.peachtalk.subscription.exception.PaymentDeclinedException;
import com.peachfive.peachtalk.subscription.exception.PaymentGatewayUnavailableException;
import com.peachfive.peachtalk.subscription.service.FakePaymentGateway;
import com.peachfive.peachtalk.subscription.service.FakePaymentGateway.NextCall;
import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

// 가짜 결제 채널 동작 (스프링·DB 없이 단위 테스트)
// 224·226·233 테스트가 이 가짜를 쓰므로, 토스와 같은 규칙으로 움직이는지 확인한다
class FakePaymentGatewayTest {

    private static final String CUSTOMER_KEY = "cus_test_0000000000000001";
    private static final Instant NOW = Instant.parse("2026-11-02T01:00:00Z");

    private FakePaymentGateway gateway;

    @BeforeEach
    void setUp() {
        gateway = new FakePaymentGateway(Clock.fixed(NOW, ZoneId.of("Asia/Seoul")));
    }

    private IssuedCard issue() {
        return gateway.issueBillingKey(CUSTOMER_KEY, "auth_test");
    }

    private BillingPaymentRequest request(IssuedCard card, String orderId) {
        return new BillingPaymentRequest(card.billingKey(), CUSTOMER_KEY, orderId, "Pro 1개월", 4900);
    }

    @Test
    void issueBillingKey_returnsCard_andKeepsKey() {
        IssuedCard card = issue();

        assertThat(card.billingKey()).startsWith("fake_bk_");
        assertThat(card.cardCompany()).isEqualTo(FakePaymentGateway.CARD_COMPANY);
        assertThat(card.cardMaskedNumber()).isEqualTo(FakePaymentGateway.CARD_MASKED_NUMBER);
        assertThat(gateway.hasBillingKey(card.billingKey())).isTrue();
        assertThat(gateway.providerName()).isEqualTo("FAKE");
    }

    @Test
    void issuedCard_andRequest_hideBillingKeyInToString() {
        IssuedCard card = issue();

        assertThat(card.toString()).doesNotContain(card.billingKey());
        assertThat(request(card, "ord_1").toString()).doesNotContain(card.billingKey());
    }

    @Test
    void pay_approves_andLookupFindsIt() {
        IssuedCard card = issue();

        ApprovedPayment approved = gateway.payWithBillingKey(request(card, "ord_1"));

        assertThat(approved.providerPaymentKey()).startsWith("fake_pay_");
        assertThat(approved.approvedAt()).isEqualTo(OffsetDateTime.ofInstant(NOW, ZoneId.of("Asia/Seoul")));
        assertThat(approved.cardCompany()).isEqualTo(FakePaymentGateway.CARD_COMPANY);
        PaymentLookup lookup = gateway.findPaymentByOrderId("ord_1").orElseThrow();
        assertThat(lookup.isApproved()).isTrue();
        assertThat(lookup.amount()).isEqualTo(4900);
        assertThat(lookup.providerPaymentKey()).isEqualTo(approved.providerPaymentKey());
    }

    @Test
    void pay_sameOrderIdTwice_paysOnce() {
        IssuedCard card = issue();

        ApprovedPayment first = gateway.payWithBillingKey(request(card, "ord_1"));
        ApprovedPayment second = gateway.payWithBillingKey(request(card, "ord_1"));

        assertThat(second.providerPaymentKey()).isEqualTo(first.providerPaymentKey());
    }

    @Test
    void pay_declined_throwsWithProviderCode_andLookupShowsFailed() {
        IssuedCard card = issue();
        gateway.nextCall(NextCall.DECLINE);

        assertThatThrownBy(() -> gateway.payWithBillingKey(request(card, "ord_1")))
                .isInstanceOfSatisfying(PaymentDeclinedException.class, e -> {
                    assertThat(e.getErrorCode()).isEqualTo(ErrorCode.PAYMENT_FAILED);
                    assertThat(e.getProviderCode()).isEqualTo("REJECT_CARD_PAYMENT");
                });
        assertThat(gateway.findPaymentByOrderId("ord_1").orElseThrow().status())
                .isEqualTo(PaymentLookup.Status.FAILED);
    }

    @Test
    void pay_unavailable_leavesNoPayment() {
        IssuedCard card = issue();
        gateway.nextCall(NextCall.UNAVAILABLE);

        assertThatThrownBy(() -> gateway.payWithBillingKey(request(card, "ord_1")))
                .isInstanceOfSatisfying(PaymentGatewayUnavailableException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.PG_UNAVAILABLE));
        assertThat(gateway.findPaymentByOrderId("ord_1")).isEmpty();
    }

    @Test
    void pay_approvedButUnavailable_lookupShowsApproved() {
        IssuedCard card = issue();
        gateway.nextCall(NextCall.APPROVE_BUT_UNAVAILABLE);

        assertThatThrownBy(() -> gateway.payWithBillingKey(request(card, "ord_1")))
                .isInstanceOf(PaymentGatewayUnavailableException.class);
        assertThat(gateway.findPaymentByOrderId("ord_1").orElseThrow().isApproved()).isTrue();
    }

    @Test
    void nextCall_appliesToOneCallOnly() {
        IssuedCard card = issue();
        gateway.nextCall(NextCall.UNAVAILABLE);

        assertThatThrownBy(() -> gateway.payWithBillingKey(request(card, "ord_1")))
                .isInstanceOf(PaymentGatewayUnavailableException.class);
        assertThat(gateway.payWithBillingKey(request(card, "ord_1")).providerPaymentKey()).isNotNull();
    }

    @Test
    void delete_removesKey_andPayingWithItIsDeclined() {
        IssuedCard card = issue();

        gateway.deleteBillingKey(card.billingKey());

        assertThat(gateway.hasBillingKey(card.billingKey())).isFalse();
        assertThatThrownBy(() -> gateway.payWithBillingKey(request(card, "ord_1")))
                .isInstanceOfSatisfying(PaymentDeclinedException.class,
                        e -> assertThat(e.getProviderCode()).isEqualTo("ALREADY_REMOVED_BILLING_KEY"));
    }

    @Test
    void delete_twice_succeeds() {
        IssuedCard card = issue();

        gateway.deleteBillingKey(card.billingKey());
        gateway.deleteBillingKey(card.billingKey());

        assertThat(gateway.hasBillingKey(card.billingKey())).isFalse();
    }

    @Test
    void delete_unavailable_keepsKey() {
        IssuedCard card = issue();
        gateway.nextCall(NextCall.UNAVAILABLE);

        assertThatThrownBy(() -> gateway.deleteBillingKey(card.billingKey()))
                .isInstanceOf(PaymentGatewayUnavailableException.class);
        assertThat(gateway.hasBillingKey(card.billingKey())).isTrue();
    }

    // ── 결제 취소 (S15P31C109-233) ──

    @Test
    void cancel_approvedPayment_lookupShowsCanceled_andTwiceSucceeds() {
        ApprovedPayment approved = gateway.payWithBillingKey(request(issue(), "ord_1"));

        gateway.cancelPayment(approved.providerPaymentKey(), "ord_1", "중복 결제 자동 취소");
        gateway.cancelPayment(approved.providerPaymentKey(), "ord_1", "중복 결제 자동 취소");   // 이미 취소 → 성공

        PaymentLookup lookup = gateway.findPaymentByOrderId("ord_1").orElseThrow();
        assertThat(lookup.status()).isEqualTo(PaymentLookup.Status.CANCELED);
        assertThat(lookup.providerPaymentKey()).isEqualTo(approved.providerPaymentKey());
    }

    @Test
    void cancel_unknownPayment_isRejected() {
        assertThatThrownBy(() -> gateway.cancelPayment("fake_pay_none", "ord_none", "중복 결제 자동 취소"))
                .isInstanceOfSatisfying(PaymentCancelRejectedException.class,
                        e -> assertThat(e.getProviderCode()).isEqualTo("NOT_FOUND_PAYMENT"));
    }

    @Test
    void cancel_failedPayment_isRejected() {
        IssuedCard card = issue();
        gateway.nextCall(NextCall.DECLINE);
        assertThatThrownBy(() -> gateway.payWithBillingKey(request(card, "ord_1")))
                .isInstanceOf(PaymentDeclinedException.class);

        assertThatThrownBy(() -> gateway.cancelPayment("fake_pay_none", "ord_1", "중복 결제 자동 취소"))
                .isInstanceOf(PaymentCancelRejectedException.class);
    }

    @Test
    void cancel_declineSetting_isRejected_andKeepsApproved() {
        ApprovedPayment approved = gateway.payWithBillingKey(request(issue(), "ord_1"));
        gateway.nextCall(NextCall.DECLINE);

        assertThatThrownBy(() -> gateway.cancelPayment(approved.providerPaymentKey(), "ord_1", "중복 결제 자동 취소"))
                .isInstanceOfSatisfying(PaymentCancelRejectedException.class,
                        e -> assertThat(e.getProviderCode()).isEqualTo("NOT_CANCELABLE_PAYMENT"));
        assertThat(gateway.findPaymentByOrderId("ord_1").orElseThrow().isApproved()).isTrue();
    }

    @Test
    void cancel_unavailable_keepsApproved() {
        ApprovedPayment approved = gateway.payWithBillingKey(request(issue(), "ord_1"));
        gateway.nextCall(NextCall.UNAVAILABLE);

        assertThatThrownBy(() -> gateway.cancelPayment(approved.providerPaymentKey(), "ord_1", "중복 결제 자동 취소"))
                .isInstanceOf(PaymentGatewayUnavailableException.class);
        assertThat(gateway.findPaymentByOrderId("ord_1").orElseThrow().isApproved()).isTrue();
    }

    @Test
    void cancel_doneButUnavailable_lookupShowsCanceled() {
        ApprovedPayment approved = gateway.payWithBillingKey(request(issue(), "ord_1"));
        gateway.nextCall(NextCall.APPROVE_BUT_UNAVAILABLE);

        assertThatThrownBy(() -> gateway.cancelPayment(approved.providerPaymentKey(), "ord_1", "중복 결제 자동 취소"))
                .isInstanceOf(PaymentGatewayUnavailableException.class);
        assertThat(gateway.findPaymentByOrderId("ord_1").orElseThrow().status())
                .isEqualTo(PaymentLookup.Status.CANCELED);
    }

    // ── 부분 취소 (S15P31C109-385) ──

    private static PartialCancelRequest partial(ApprovedPayment paid, int amount, String key) {
        return new PartialCancelRequest(paid.providerPaymentKey(), amount, key, "즉시 해지 남은 기간 환불");
    }

    @Test
    void partialCancel_approvedPayment_returnsTransaction_andSameKeyTwiceCancelsOnce() {
        ApprovedPayment paid = gateway.payWithBillingKey(request(issue(), "ord_1"));

        PartialCancelResult first = gateway.cancelPartially(partial(paid, 3103, "refund_1"));
        PartialCancelResult again = gateway.cancelPartially(partial(paid, 3103, "refund_1"));

        assertThat(first.transactionKey()).startsWith("fake_tx_");
        assertThat(first.cancelAmount()).isEqualTo(3103);
        assertThat(first.canceledAt()).isEqualTo(OffsetDateTime.ofInstant(NOW, ZoneId.of("Asia/Seoul")));
        assertThat(again).isEqualTo(first);
        assertThat(gateway.canceledAmount(paid.providerPaymentKey())).isEqualTo(3103);
    }

    @Test
    void partialCancel_overRemainingAmount_isRejected() {
        ApprovedPayment paid = gateway.payWithBillingKey(request(issue(), "ord_1"));
        gateway.cancelPartially(partial(paid, 4000, "refund_1"));

        assertThatThrownBy(() -> gateway.cancelPartially(partial(paid, 901, "refund_2")))
                .isInstanceOfSatisfying(PaymentCancelRejectedException.class,
                        e -> assertThat(e.getProviderCode()).isEqualTo("NOT_CANCELABLE_AMOUNT"));
        assertThat(gateway.cancelPartially(partial(paid, 900, "refund_3")).cancelAmount()).isEqualTo(900);
    }

    @Test
    void partialCancel_unknownOrFullyCanceledPayment_isRejected() {
        assertThatThrownBy(() -> gateway.cancelPartially(new PartialCancelRequest("fake_pay_none", 100, "refund_1", "환불")))
                .isInstanceOfSatisfying(PaymentCancelRejectedException.class,
                        e -> assertThat(e.getProviderCode()).isEqualTo("NOT_FOUND_PAYMENT"));

        ApprovedPayment paid = gateway.payWithBillingKey(request(issue(), "ord_1"));
        gateway.cancelPayment(paid.providerPaymentKey(), "ord_1", "중복 결제 자동 취소");
        assertThatThrownBy(() -> gateway.cancelPartially(partial(paid, 100, "refund_2")))
                .isInstanceOfSatisfying(PaymentCancelRejectedException.class,
                        e -> assertThat(e.getProviderCode()).isEqualTo("ALREADY_CANCELED_PAYMENT"));
    }

    @Test
    void partialCancel_declineSetting_isRejected_andCancelsNothing() {
        ApprovedPayment paid = gateway.payWithBillingKey(request(issue(), "ord_1"));
        gateway.nextCall(NextCall.DECLINE);

        assertThatThrownBy(() -> gateway.cancelPartially(partial(paid, 3103, "refund_1")))
                .isInstanceOfSatisfying(PaymentCancelRejectedException.class,
                        e -> assertThat(e.getProviderCode()).isEqualTo("NOT_CANCELABLE_PAYMENT"));
        assertThat(gateway.canceledAmount(paid.providerPaymentKey())).isZero();
    }

    @Test
    void partialCancel_unavailable_cancelsNothing_andRetryWithSameKeySucceeds() {
        ApprovedPayment paid = gateway.payWithBillingKey(request(issue(), "ord_1"));
        gateway.nextCall(NextCall.UNAVAILABLE);

        assertThatThrownBy(() -> gateway.cancelPartially(partial(paid, 3103, "refund_1")))
                .isInstanceOf(PaymentGatewayUnavailableException.class);
        assertThat(gateway.canceledAmount(paid.providerPaymentKey())).isZero();

        gateway.cancelPartially(partial(paid, 3103, "refund_1"));
        assertThat(gateway.canceledAmount(paid.providerPaymentKey())).isEqualTo(3103);
    }

    @Test
    void partialCancel_doneButUnavailable_retryWithSameKeyReturnsSameResult_andCancelsOnce() {
        ApprovedPayment paid = gateway.payWithBillingKey(request(issue(), "ord_1"));
        gateway.nextCall(NextCall.APPROVE_BUT_UNAVAILABLE);

        assertThatThrownBy(() -> gateway.cancelPartially(partial(paid, 3103, "refund_1")))
                .isInstanceOf(PaymentGatewayUnavailableException.class);
        assertThat(gateway.canceledAmount(paid.providerPaymentKey())).isEqualTo(3103);

        PartialCancelResult retried = gateway.cancelPartially(partial(paid, 3103, "refund_1"));
        assertThat(retried.cancelAmount()).isEqualTo(3103);
        assertThat(gateway.canceledAmount(paid.providerPaymentKey())).isEqualTo(3103);
    }

    @Test
    void issue_declined_and_unavailable() {
        gateway.nextCall(NextCall.DECLINE);
        assertThatThrownBy(this::issue).isInstanceOf(PaymentDeclinedException.class);

        gateway.nextCall(NextCall.UNAVAILABLE);
        assertThatThrownBy(this::issue).isInstanceOf(PaymentGatewayUnavailableException.class);
    }

    @Test
    void reset_clearsEverything() {
        IssuedCard card = issue();
        ApprovedPayment paid = gateway.payWithBillingKey(request(card, "ord_1"));
        gateway.cancelPartially(partial(paid, 100, "refund_1"));
        gateway.nextCall(NextCall.DECLINE);

        gateway.reset();

        assertThat(gateway.hasBillingKey(card.billingKey())).isFalse();
        assertThat(gateway.findPaymentByOrderId("ord_1")).isEmpty();
        assertThat(gateway.canceledAmount(paid.providerPaymentKey())).isZero();
        assertThat(issue().billingKey()).isNotNull();   // DECLINE 설정도 지워졌다
    }
}
