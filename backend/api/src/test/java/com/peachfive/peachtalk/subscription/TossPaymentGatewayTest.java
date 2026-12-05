package com.peachfive.peachtalk.subscription;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withException;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import com.peachfive.peachtalk.subscription.dto.ApprovedPayment;
import com.peachfive.peachtalk.subscription.dto.BillingPaymentRequest;
import com.peachfive.peachtalk.subscription.dto.IssuedCard;
import com.peachfive.peachtalk.subscription.dto.PartialCancelRequest;
import com.peachfive.peachtalk.subscription.dto.PartialCancelResult;
import com.peachfive.peachtalk.subscription.dto.PaymentLookup;
import com.peachfive.peachtalk.subscription.exception.PaymentCancelRejectedException;
import com.peachfive.peachtalk.subscription.exception.PaymentDeclinedException;
import com.peachfive.peachtalk.subscription.exception.PaymentGatewayUnavailableException;
import com.peachfive.peachtalk.subscription.service.TossPaymentGateway;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.OffsetDateTime;
import java.util.Base64;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

// 토스 연결부 단위 테스트. 실제 토스 대신 가짜 HTTP 서버(MockRestServiceServer)가 토스 응답을 흉내 낸다
// 응답 모양은 2026-11-02 테스트 키로 받은 실제 응답을 바탕으로 했다 (값은 가짜)
@ExtendWith(OutputCaptureExtension.class)
class TossPaymentGatewayTest {

    private static final String BASE_URL = "https://api.tosspayments.com";
    private static final String SECRET_KEY = "test_sk_dummy0000000000000";
    private static final String BILLING_KEY = "bk_SECRET_billing_key_value";
    private static final String CUSTOMER_KEY = "cus_test_0000000000000001";

    private MockRestServiceServer server;
    private TossPaymentGateway gateway;

    @BeforeEach
    void setUp() {
        RestClient.Builder builder = RestClient.builder();
        server = MockRestServiceServer.bindTo(builder).build();
        gateway = new TossPaymentGateway(builder, BASE_URL, SECRET_KEY);
    }

    private static BillingPaymentRequest payRequest(String orderId) {
        return new BillingPaymentRequest(BILLING_KEY, CUSTOMER_KEY, orderId, "Pro 1개월", 4900);
    }

    private static String error(String code, String message) {
        return "{\"code\":\"" + code + "\",\"message\":\"" + message + "\"}";
    }

    // 실제 토스 결제 응답에서 값만 바꾼 것. 우리가 쓰지 않는 필드도 그대로 둬서 무시되는지 확인한다
    private static String payment(String orderId, String status, String issuerCode) {
        return """
                {"mId":"tvivarepublica2","lastTransactionKey":"txrd_dummy","paymentKey":"tviva_dummy_paykey",
                 "orderId":"%s","orderName":"Pro 1 month","taxExemptionAmount":0,"status":"%s",
                 "requestedAt":"2026-11-02T09:59:14+09:00","approvedAt":"2026-11-02T09:59:14+09:00",
                 "useEscrow":false,"cultureExpense":false,
                 "card":{"issuerCode":"%s","acquirerCode":"11","number":"53651093****123*","installmentPlanMonths":0,
                         "isInterestFree":false,"approveNo":"00000000","useCardPoint":false,"cardType":"체크",
                         "ownerType":"개인","acquireStatus":"READY","amount":4900},
                 "secret":"ps_dummy_secret","type":"BILLING","country":"KR","failure":null,
                 "currency":"KRW","totalAmount":4900,"balanceAmount":4900,"method":"카드","version":"2024-06-01"}
                """.formatted(orderId, status, issuerCode);
    }

    // ── 공통 ───────────────────────────────────────────

    @Test
    void sendsBasicAuth_withSecretKeyAndColon() {
        String expected = "Basic " + Base64.getEncoder()
                .encodeToString((SECRET_KEY + ":").getBytes(StandardCharsets.UTF_8));
        server.expect(requestTo(BASE_URL + "/v1/billing/" + BILLING_KEY))
                .andExpect(header("Authorization", expected))
                .andRespond(withSuccess());

        gateway.deleteBillingKey(BILLING_KEY);

        server.verify();
    }

    @Test
    void constructor_rejectsMissingOrWidgetSecretKey() {
        assertThatThrownBy(() -> new TossPaymentGateway(RestClient.builder(), BASE_URL, ""))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("TOSS_SECRET_KEY");
        assertThatThrownBy(() -> new TossPaymentGateway(RestClient.builder(), BASE_URL, "test_gsk_dummy"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageNotContaining("test_gsk_dummy");
    }

    // ── 빌링키 발급 ─────────────────────────────────────

    @Test
    void issue_sendsAuthKey_andMapsCardCompany() {
        server.expect(requestTo(BASE_URL + "/v1/billing/authorizations/issue"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(content().json("{\"authKey\":\"auth_1\",\"customerKey\":\"" + CUSTOMER_KEY + "\"}"))
                .andRespond(withSuccess("""
                        {"mId":"tvivarepublica2","customerKey":"%s","authenticatedAt":"2026-11-02T09:58:00+09:00",
                         "method":"카드","billingKey":"%s",
                         "card":{"issuerCode":"41","acquirerCode":"41","number":"43301234****123*",
                                 "cardType":"신용","ownerType":"개인"}}
                        """.formatted(CUSTOMER_KEY, BILLING_KEY), MediaType.APPLICATION_JSON));

        IssuedCard card = gateway.issueBillingKey(CUSTOMER_KEY, "auth_1");

        assertThat(card.billingKey()).isEqualTo(BILLING_KEY);
        assertThat(card.cardCompany()).isEqualTo("신한");
        assertThat(card.cardMaskedNumber()).isEqualTo("43301234****123*");
    }

    @Test
    void issue_cardRejected_isDeclined() {
        server.expect(requestTo(BASE_URL + "/v1/billing/authorizations/issue"))
                .andRespond(withStatus(HttpStatus.BAD_REQUEST).contentType(MediaType.APPLICATION_JSON)
                        .body(error("INVALID_CARD_EXPIRATION", "카드 정보를 다시 확인해주세요.")));

        assertThatThrownBy(() -> gateway.issueBillingKey(CUSTOMER_KEY, "auth_1"))
                .isInstanceOfSatisfying(PaymentDeclinedException.class,
                        e -> assertThat(e.getProviderCode()).isEqualTo("INVALID_CARD_EXPIRATION"));
    }

    @Test
    void issue_unknownCardCode_showsOtherCard() {
        server.expect(requestTo(BASE_URL + "/v1/billing/authorizations/issue"))
                .andRespond(withSuccess("{\"billingKey\":\"" + BILLING_KEY
                        + "\",\"card\":{\"issuerCode\":\"ZZ\",\"number\":\"1234****\"}}", MediaType.APPLICATION_JSON));

        assertThat(gateway.issueBillingKey(CUSTOMER_KEY, "auth_1").cardCompany()).isEqualTo("기타 카드");
    }

    // ── 빌링키 결제 ─────────────────────────────────────

    @Test
    void pay_sendsIdempotencyKey_andReturnsApproval() {
        server.expect(requestTo(BASE_URL + "/v1/billing/" + BILLING_KEY))
                .andExpect(method(HttpMethod.POST))
                .andExpect(header("Idempotency-Key", "ord_1"))
                .andExpect(content().json("""
                        {"customerKey":"%s","amount":4900,"orderId":"ord_1","orderName":"Pro 1개월"}
                        """.formatted(CUSTOMER_KEY)))
                .andRespond(withSuccess(payment("ord_1", "DONE", "15"), MediaType.APPLICATION_JSON));

        ApprovedPayment approved = gateway.payWithBillingKey(payRequest("ord_1"));

        assertThat(approved.providerPaymentKey()).isEqualTo("tviva_dummy_paykey");
        assertThat(approved.approvedAt()).isEqualTo(OffsetDateTime.parse("2026-11-02T09:59:14+09:00"));
        assertThat(approved.cardCompany()).isEqualTo("카카오뱅크");
        assertThat(approved.cardMaskedNumber()).isEqualTo("53651093****123*");
    }

    @Test
    void pay_cardRejected_isDeclined_withProviderCode() {
        server.expect(requestTo(BASE_URL + "/v1/billing/" + BILLING_KEY))
                .andRespond(withStatus(HttpStatus.FORBIDDEN).contentType(MediaType.APPLICATION_JSON)
                        .body(error("REJECT_CARD_PAYMENT", "한도초과 혹은 잔액부족으로 결제에 실패했습니다.")));

        assertThatThrownBy(() -> gateway.payWithBillingKey(payRequest("ord_1")))
                .isInstanceOfSatisfying(PaymentDeclinedException.class, e -> {
                    assertThat(e.getProviderCode()).isEqualTo("REJECT_CARD_PAYMENT");
                    assertThat(e.getProviderMessage()).contains("한도초과");
                });
    }

    @Test
    void pay_withRemovedBillingKey_isDeclined() {
        server.expect(requestTo(BASE_URL + "/v1/billing/" + BILLING_KEY))
                .andRespond(withStatus(HttpStatus.BAD_REQUEST).contentType(MediaType.APPLICATION_JSON)
                        .body(error("ALREADY_REMOVED_BILLING_KEY", "이미 삭제된 빌링키입니다.")));

        assertThatThrownBy(() -> gateway.payWithBillingKey(payRequest("ord_1")))
                .isInstanceOfSatisfying(PaymentDeclinedException.class,
                        e -> assertThat(e.getProviderCode()).isEqualTo("ALREADY_REMOVED_BILLING_KEY"));
    }

    @Test
    void pay_serverError_isUnavailable() {
        server.expect(requestTo(BASE_URL + "/v1/billing/" + BILLING_KEY))
                .andRespond(withStatus(HttpStatus.INTERNAL_SERVER_ERROR).contentType(MediaType.APPLICATION_JSON)
                        .body(error("FAILED_INTERNAL_SYSTEM_PROCESSING", "내부 시스템 처리 작업이 실패했습니다.")));

        assertThatThrownBy(() -> gateway.payWithBillingKey(payRequest("ord_1")))
                .isInstanceOf(PaymentGatewayUnavailableException.class);
    }

    @Test
    void pay_ourMistake_isUnavailable_notDeclined() {
        server.expect(requestTo(BASE_URL + "/v1/billing/" + BILLING_KEY))
                .andRespond(withStatus(HttpStatus.UNAUTHORIZED).contentType(MediaType.APPLICATION_JSON)
                        .body(error("UNAUTHORIZED_KEY", "인증되지 않은 시크릿 키 혹은 클라이언트 키 입니다.")));

        assertThatThrownBy(() -> gateway.payWithBillingKey(payRequest("ord_1")))
                .isInstanceOf(PaymentGatewayUnavailableException.class);
    }

    @Test
    void pay_stillProcessing_isUnavailable() {
        server.expect(requestTo(BASE_URL + "/v1/billing/" + BILLING_KEY))
                .andRespond(withStatus(HttpStatus.CONFLICT).contentType(MediaType.APPLICATION_JSON)
                        .body(error("IDEMPOTENT_REQUEST_PROCESSING", "이전 멱등 요청이 처리중입니다.")));

        assertThatThrownBy(() -> gateway.payWithBillingKey(payRequest("ord_1")))
                .isInstanceOf(PaymentGatewayUnavailableException.class);
    }

    @Test
    void pay_timeout_isUnavailable_andLogsNoBillingKey(CapturedOutput output) {
        server.expect(requestTo(BASE_URL + "/v1/billing/" + BILLING_KEY))
                .andRespond(withException(new SocketTimeoutException("Read timed out")));

        assertThatThrownBy(() -> gateway.payWithBillingKey(payRequest("ord_1")))
                .isInstanceOf(PaymentGatewayUnavailableException.class);
        assertThat(output).contains("ord_1").doesNotContain(BILLING_KEY).doesNotContain(SECRET_KEY);
    }

    @Test
    void pay_notDone_isUnavailable() {
        server.expect(requestTo(BASE_URL + "/v1/billing/" + BILLING_KEY))
                .andRespond(withSuccess(payment("ord_1", "IN_PROGRESS", "15"), MediaType.APPLICATION_JSON));

        assertThatThrownBy(() -> gateway.payWithBillingKey(payRequest("ord_1")))
                .isInstanceOf(PaymentGatewayUnavailableException.class);
    }

    @Test
    void pay_nonJsonErrorBody_isUnavailable() {
        server.expect(requestTo(BASE_URL + "/v1/billing/" + BILLING_KEY))
                .andRespond(withStatus(HttpStatus.BAD_GATEWAY).contentType(MediaType.TEXT_HTML)
                        .body("<html>502 Bad Gateway</html>"));

        assertThatThrownBy(() -> gateway.payWithBillingKey(payRequest("ord_1")))
                .isInstanceOf(PaymentGatewayUnavailableException.class);
    }

    // ── 주문번호 조회 ───────────────────────────────────

    @Test
    void lookup_done_isApproved_withAmount() {
        server.expect(requestTo(BASE_URL + "/v1/payments/orders/ord_1"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess(payment("ord_1", "DONE", "15"), MediaType.APPLICATION_JSON));

        PaymentLookup lookup = gateway.findPaymentByOrderId("ord_1").orElseThrow();

        assertThat(lookup.status()).isEqualTo(PaymentLookup.Status.APPROVED);
        assertThat(lookup.amount()).isEqualTo(4900);
        assertThat(lookup.providerPaymentKey()).isEqualTo("tviva_dummy_paykey");
        assertThat(lookup.cardCompany()).isEqualTo("카카오뱅크");
    }

    @Test
    void lookup_mapsCanceledAndAborted() {
        server.expect(requestTo(BASE_URL + "/v1/payments/orders/ord_c"))
                .andRespond(withSuccess(payment("ord_c", "CANCELED", "15"), MediaType.APPLICATION_JSON));
        server.expect(requestTo(BASE_URL + "/v1/payments/orders/ord_a"))
                .andRespond(withSuccess(payment("ord_a", "ABORTED", "15"), MediaType.APPLICATION_JSON));

        assertThat(gateway.findPaymentByOrderId("ord_c").orElseThrow().status())
                .isEqualTo(PaymentLookup.Status.CANCELED);
        assertThat(gateway.findPaymentByOrderId("ord_a").orElseThrow().status())
                .isEqualTo(PaymentLookup.Status.FAILED);
    }

    @Test
    void lookup_notFound_isEmpty() {
        server.expect(requestTo(BASE_URL + "/v1/payments/orders/ord_none"))
                .andRespond(withStatus(HttpStatus.NOT_FOUND).contentType(MediaType.APPLICATION_JSON)
                        .body(error("NOT_FOUND_PAYMENT", "존재하지 않는 결제 정보 입니다.")));

        assertThat(gateway.findPaymentByOrderId("ord_none")).isEmpty();
    }

    @Test
    void lookup_serverError_isUnavailable() {
        server.expect(requestTo(BASE_URL + "/v1/payments/orders/ord_1"))
                .andRespond(withStatus(HttpStatus.INTERNAL_SERVER_ERROR).contentType(MediaType.APPLICATION_JSON)
                        .body(error("FAILED_PAYMENT_INTERNAL_SYSTEM_PROCESSING", "결제가 완료되지 않았어요.")));

        assertThatThrownBy(() -> gateway.findPaymentByOrderId("ord_1"))
                .isInstanceOf(PaymentGatewayUnavailableException.class);
    }

    // ── 결제 취소 ───────────────────────────────────────

    private static final String PAYMENT_KEY = "tviva_dummy_paykey";
    private static final String CANCEL_URL = BASE_URL + "/v1/payments/" + PAYMENT_KEY + "/cancel";

    @Test
    void cancel_sendsReasonAndIdempotencyKey_andSucceeds() {
        server.expect(requestTo(CANCEL_URL))
                .andExpect(method(HttpMethod.POST))
                .andExpect(header("Idempotency-Key", "cancel_ord_1"))
                .andExpect(content().json("{\"cancelReason\":\"중복 결제 자동 취소\"}"))
                .andRespond(withSuccess(payment("ord_1", "CANCELED", "15"), MediaType.APPLICATION_JSON));

        gateway.cancelPayment(PAYMENT_KEY, "ord_1", "중복 결제 자동 취소");

        server.verify();
    }

    @Test
    void cancel_alreadyCanceled_isSuccess() {
        server.expect(requestTo(CANCEL_URL))
                .andRespond(withStatus(HttpStatus.BAD_REQUEST).contentType(MediaType.APPLICATION_JSON)
                        .body(error("ALREADY_CANCELED_PAYMENT", "이미 취소된 결제 입니다.")));

        gateway.cancelPayment(PAYMENT_KEY, "ord_1", "중복 결제 자동 취소");

        server.verify();
    }

    @Test
    void cancel_notCancelable_isRejected_withProviderCode() {
        server.expect(requestTo(CANCEL_URL))
                .andRespond(withStatus(HttpStatus.FORBIDDEN).contentType(MediaType.APPLICATION_JSON)
                        .body(error("NOT_CANCELABLE_PAYMENT", "취소 할 수 없는 결제 입니다.")));

        assertThatThrownBy(() -> gateway.cancelPayment(PAYMENT_KEY, "ord_1", "중복 결제 자동 취소"))
                .isInstanceOfSatisfying(PaymentCancelRejectedException.class,
                        e -> assertThat(e.getProviderCode()).isEqualTo("NOT_CANCELABLE_PAYMENT"));
    }

    @Test
    void cancel_notFound_isRejected() {
        server.expect(requestTo(CANCEL_URL))
                .andRespond(withStatus(HttpStatus.NOT_FOUND).contentType(MediaType.APPLICATION_JSON)
                        .body(error("NOT_FOUND_PAYMENT", "존재하지 않는 결제 정보 입니다.")));

        assertThatThrownBy(() -> gateway.cancelPayment(PAYMENT_KEY, "ord_1", "중복 결제 자동 취소"))
                .isInstanceOf(PaymentCancelRejectedException.class);
    }

    @Test
    void cancel_serverError_isUnavailable() {
        server.expect(requestTo(CANCEL_URL))
                .andRespond(withStatus(HttpStatus.INTERNAL_SERVER_ERROR).contentType(MediaType.APPLICATION_JSON)
                        .body(error("FAILED_REFUND_PROCESS", "은행 응답시간 지연이나 일시적인 오류로 환불요청에 실패했습니다.")));

        assertThatThrownBy(() -> gateway.cancelPayment(PAYMENT_KEY, "ord_1", "중복 결제 자동 취소"))
                .isInstanceOf(PaymentGatewayUnavailableException.class);
    }

    @Test
    void cancel_timeout_isUnavailable() {
        server.expect(requestTo(CANCEL_URL))
                .andRespond(withException(new SocketTimeoutException("Read timed out")));

        assertThatThrownBy(() -> gateway.cancelPayment(PAYMENT_KEY, "ord_1", "중복 결제 자동 취소"))
                .isInstanceOf(PaymentGatewayUnavailableException.class);
    }

    @Test
    void cancel_responseNotCanceled_isUnavailable() {
        server.expect(requestTo(CANCEL_URL))
                .andRespond(withSuccess(payment("ord_1", "DONE", "15"), MediaType.APPLICATION_JSON));

        assertThatThrownBy(() -> gateway.cancelPayment(PAYMENT_KEY, "ord_1", "중복 결제 자동 취소"))
                .isInstanceOf(PaymentGatewayUnavailableException.class);
    }

    @Test
    void cancel_ourMistake_isUnavailable_notRejected() {
        server.expect(requestTo(CANCEL_URL))
                .andRespond(withStatus(HttpStatus.UNAUTHORIZED).contentType(MediaType.APPLICATION_JSON)
                        .body(error("UNAUTHORIZED_KEY", "인증되지 않은 시크릿 키 혹은 클라이언트 키 입니다.")));

        assertThatThrownBy(() -> gateway.cancelPayment(PAYMENT_KEY, "ord_1", "중복 결제 자동 취소"))
                .isInstanceOf(PaymentGatewayUnavailableException.class);
    }

    // ── 부분 취소 (S15P31C109-385) ───────────────────────

    private static final String REFUND_KEY = "refund_0000000000000000000000000001";

    private static PartialCancelRequest partialRequest(int amount) {
        return new PartialCancelRequest(PAYMENT_KEY, amount, REFUND_KEY, "즉시 해지 남은 기간 환불");
    }

    // 토스 결제 객체에 cancels 목록을 붙인 응답. 취소 항목은 (거래 키, 금액, 상태) 순
    private static String partiallyCanceled(String status, String... cancels) {
        StringBuilder items = new StringBuilder();
        for (int i = 0; i < cancels.length; i += 3) {
            if (items.length() > 0) {
                items.append(',');
            }
            items.append("""
                    {"transactionKey":"%s","cancelReason":"즉시 해지 남은 기간 환불","taxExemptionAmount":0,
                     "canceledAt":"2026-11-13T10:00:00+09:00","cancelAmount":%s,"taxFreeAmount":0,
                     "refundableAmount":0,"cancelStatus":"%s","cancelRequestId":null}
                    """.formatted(cancels[i], cancels[i + 1], cancels[i + 2]));
        }
        return """
                {"mId":"tvivarepublica2","paymentKey":"tviva_dummy_paykey","orderId":"ord_1","status":"%s",
                 "approvedAt":"2026-11-01T00:00:03+09:00","type":"BILLING","totalAmount":4900,"balanceAmount":1797,
                 "card":{"issuerCode":"15","number":"53651093****123*"},"cancels":[%s]}
                """.formatted(status, items);
    }

    @Test
    void partialCancel_sendsAmountAndRefundKey_andReturnsTransaction() {
        server.expect(requestTo(CANCEL_URL))
                .andExpect(method(HttpMethod.POST))
                .andExpect(header("Idempotency-Key", REFUND_KEY))
                .andExpect(content().json("{\"cancelReason\":\"즉시 해지 남은 기간 환불\",\"cancelAmount\":3103}"))
                .andRespond(withSuccess(partiallyCanceled("PARTIAL_CANCELED", "tx_refund_1", "3103", "DONE"),
                        MediaType.APPLICATION_JSON));

        PartialCancelResult result = gateway.cancelPartially(partialRequest(3103));

        assertThat(result.transactionKey()).isEqualTo("tx_refund_1");
        assertThat(result.cancelAmount()).isEqualTo(3103);
        assertThat(result.canceledAt()).isEqualTo(OffsetDateTime.parse("2026-11-13T10:00:00+09:00"));
        server.verify();
    }

    @Test
    void partialCancel_picksLatestDoneCancelOfSameAmount() {
        // 앞선 다른 취소가 있어도 이번 금액의 최근 완료 취소를 고른다
        server.expect(requestTo(CANCEL_URL))
                .andRespond(withSuccess(partiallyCanceled("PARTIAL_CANCELED",
                        "tx_old", "1000", "DONE",
                        "tx_refund_1", "3103", "DONE"), MediaType.APPLICATION_JSON));

        assertThat(gateway.cancelPartially(partialRequest(3103)).transactionKey()).isEqualTo("tx_refund_1");
    }

    @Test
    void partialCancel_noDoneCancelInResponse_isUnavailable() {
        // 응답에 이번 취소가 완료 상태로 없으면 끝났는지 모른다 → 같은 키로 다시 요청할 수 있게 결과 모름
        server.expect(requestTo(CANCEL_URL))
                .andRespond(withSuccess(partiallyCanceled("PARTIAL_CANCELED", "tx_refund_1", "3103", "IN_PROGRESS"),
                        MediaType.APPLICATION_JSON));

        assertThatThrownBy(() -> gateway.cancelPartially(partialRequest(3103)))
                .isInstanceOf(PaymentGatewayUnavailableException.class);
    }

    @Test
    void partialCancel_responseWithoutCancels_isUnavailable() {
        server.expect(requestTo(CANCEL_URL))
                .andRespond(withSuccess(payment("ord_1", "DONE", "15"), MediaType.APPLICATION_JSON));

        assertThatThrownBy(() -> gateway.cancelPartially(partialRequest(3103)))
                .isInstanceOf(PaymentGatewayUnavailableException.class);
    }

    @Test
    void partialCancel_alreadyFullyCanceled_isRejected_notSuccess() {
        // 전액 취소와 달리 성공으로 보지 않는다: 우리 환불이 들어갔는지 알 수 없다
        server.expect(requestTo(CANCEL_URL))
                .andRespond(withStatus(HttpStatus.BAD_REQUEST).contentType(MediaType.APPLICATION_JSON)
                        .body(error("ALREADY_CANCELED_PAYMENT", "이미 취소된 결제 입니다.")));

        assertThatThrownBy(() -> gateway.cancelPartially(partialRequest(3103)))
                .isInstanceOfSatisfying(PaymentCancelRejectedException.class,
                        e -> assertThat(e.getProviderCode()).isEqualTo("ALREADY_CANCELED_PAYMENT"));
    }

    @Test
    void partialCancel_notCancelableAmount_isRejected() {
        server.expect(requestTo(CANCEL_URL))
                .andRespond(withStatus(HttpStatus.FORBIDDEN).contentType(MediaType.APPLICATION_JSON)
                        .body(error("NOT_CANCELABLE_AMOUNT", "취소 할 수 없는 금액 입니다.")));

        assertThatThrownBy(() -> gateway.cancelPartially(partialRequest(9999)))
                .isInstanceOfSatisfying(PaymentCancelRejectedException.class,
                        e -> assertThat(e.getProviderCode()).isEqualTo("NOT_CANCELABLE_AMOUNT"));
    }

    @Test
    void partialCancel_stillProcessing_isUnavailable() {
        // 같은 멱등키 요청이 아직 처리 중 → 잠시 뒤 같은 키로 다시
        server.expect(requestTo(CANCEL_URL))
                .andRespond(withStatus(HttpStatus.CONFLICT).contentType(MediaType.APPLICATION_JSON)
                        .body(error("IDEMPOTENT_REQUEST_PROCESSING", "이전 멱등 요청이 처리 중입니다.")));

        assertThatThrownBy(() -> gateway.cancelPartially(partialRequest(3103)))
                .isInstanceOf(PaymentGatewayUnavailableException.class);
    }

    @Test
    void partialCancel_timeout_isUnavailable() {
        server.expect(requestTo(CANCEL_URL))
                .andRespond(withException(new SocketTimeoutException("Read timed out")));

        assertThatThrownBy(() -> gateway.cancelPartially(partialRequest(3103)))
                .isInstanceOf(PaymentGatewayUnavailableException.class);
    }

    @Test
    void partialCancelRequest_rejectsZeroOrNegativeAmount() {
        assertThatThrownBy(() -> partialRequest(0)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> partialRequest(-1)).isInstanceOf(IllegalArgumentException.class);
    }

    // ── 빌링키 삭제 ─────────────────────────────────────

    @Test
    void delete_ok() {
        server.expect(requestTo(BASE_URL + "/v1/billing/" + BILLING_KEY))
                .andExpect(method(HttpMethod.DELETE))
                .andRespond(withSuccess());

        gateway.deleteBillingKey(BILLING_KEY);

        server.verify();
    }

    @Test
    void delete_alreadyRemoved_isSuccess() {
        server.expect(requestTo(BASE_URL + "/v1/billing/" + BILLING_KEY))
                .andRespond(withStatus(HttpStatus.BAD_REQUEST).contentType(MediaType.APPLICATION_JSON)
                        .body(error("ALREADY_REMOVED_BILLING_KEY", "이미 삭제된 빌링키입니다.")));

        gateway.deleteBillingKey(BILLING_KEY);

        server.verify();
    }

    @Test
    void delete_serverError_isUnavailable_andLogsNoBillingKey(CapturedOutput output) {
        server.expect(requestTo(BASE_URL + "/v1/billing/" + BILLING_KEY))
                .andRespond(withStatus(HttpStatus.INTERNAL_SERVER_ERROR).contentType(MediaType.APPLICATION_JSON)
                        .body(error("FAILED_INTERNAL_SYSTEM_PROCESSING", "내부 시스템 처리 작업이 실패했습니다.")));

        assertThatThrownBy(() -> gateway.deleteBillingKey(BILLING_KEY))
                .isInstanceOf(PaymentGatewayUnavailableException.class);
        assertThat(output).contains("DELETE").doesNotContain(BILLING_KEY);
    }
}
