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
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.Base64;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

// 토스페이먼츠 자동결제(빌링) 연결부. peachtalk.payment.gateway=toss 일 때 등록된다 (S15P31C109-223)
// API: https://docs.tosspayments.com/reference (빌링키 발급·자동결제 승인·주문번호 조회·결제 취소(전액·부분)·빌링키 삭제)
//
// 실패 분류
// - 카드 문제 4xx (DECLINE_CODES)                → PaymentDeclinedException (402)
// - 결제 취소를 할 수 없음 (CANCEL_REJECT_CODES)   → PaymentCancelRejectedException (복구 작업 안에서만)
// - 5xx·연결 실패·시간 초과·처리 중(409)           → PaymentGatewayUnavailableException (502), WARN
// - 그 밖의 4xx (잘못된 키·요청 형식 등 우리 쪽 잘못) → PaymentGatewayUnavailableException (502), ERROR
//
// 빌링키는 URL 경로에 들어간다. 예외 메시지에 URL이 섞일 수 있어 RestClient 예외 메시지는 로그에 남기지 않는다
// 응답에도 secret 필드가 있으므로 응답 원문을 로그에 남기지 않는다
@Component
@ConditionalOnProperty(name = "peachtalk.payment.gateway", havingValue = "toss")
public class TossPaymentGateway implements PaymentGateway {

    private static final Logger log = LoggerFactory.getLogger(TossPaymentGateway.class);

    public static final String PROVIDER_NAME = "TOSS";

    // 카드사·카드 상태 때문에 거절된 경우. 같은 카드로 다시 시도해도 안 된다
    // https://docs.tosspayments.com/reference/error-codes (빌링키 발급·자동결제 승인)
    static final Set<String> DECLINE_CODES = Set.of(
            "REJECT_CARD_PAYMENT",
            "REJECT_CARD_COMPANY",
            "REJECT_ACCOUNT_PAYMENT",
            "INVALID_STOPPED_CARD",
            "INVALID_REJECT_CARD",
            "INVALID_CARD_EXPIRATION",
            "INVALID_CARD_NUMBER",
            "INVALID_CARD_LOST_OR_STOLEN",
            "INVALID_CARD_PASSWORD",
            "INVALID_CARD_IDENTITY",
            "INVALID_BIRTH_DAY_FORMAT",
            "NOT_SUPPORTED_CARD_TYPE",
            "NOT_REGISTERED_CARD_COMPANY",
            "EXCEED_MAX_AUTH_COUNT"
    );

    // 이미 지운 빌링키. 삭제에서는 성공으로, 결제에서는 거절로 본다 (2026-11-02 테스트 키로 확인)
    static final String ALREADY_REMOVED_BILLING_KEY = "ALREADY_REMOVED_BILLING_KEY";
    // 주문번호 조회 결과 없음
    static final String NOT_FOUND_PAYMENT = "NOT_FOUND_PAYMENT";
    // 이미 취소(환불)된 결제. 취소에서는 성공으로 본다
    private static final Set<String> ALREADY_CANCELED_CODES = Set.of(
            "ALREADY_CANCELED_PAYMENT",
            "ALREADY_REFUND_PAYMENT"
    );
    // 취소할 수 없는 결제. 다시 요청해도 같은 결과라 사람이 확인해야 한다
    // https://docs.tosspayments.com/reference/error-codes (결제 취소)
    static final Set<String> CANCEL_REJECT_CODES = Set.of(
            "NOT_CANCELABLE_PAYMENT",
            "NOT_CANCELABLE_AMOUNT",
            "NOT_CANCELABLE_PAYMENT_FOR_DORMANT_USER",
            "REFUND_REJECTED",
            "NOT_FOUND_PAYMENT"
    );
    // 잠시 뒤 다시 하면 되는 경우 (같은 멱등키 요청이 아직 처리 중, 연속 요청 제한)
    private static final Set<String> RETRYABLE_CODES = Set.of(
            "IDEMPOTENT_REQUEST_PROCESSING",
            "FORBIDDEN_CONSECUTIVE_REQUEST"
    );

    private final RestClient restClient;

    @Autowired
    public TossPaymentGateway(@Value("${peachtalk.payment.toss.base-url}") String baseUrl,
                              @Value("${peachtalk.payment.toss.secret-key}") String secretKey,
                              @Value("${peachtalk.payment.toss.connect-timeout}") Duration connectTimeout,
                              @Value("${peachtalk.payment.toss.read-timeout}") Duration readTimeout) {
        this(RestClient.builder().requestFactory(requestFactory(connectTimeout, readTimeout)), baseUrl, secretKey);
    }

    // 테스트에서 가짜 HTTP 서버(MockRestServiceServer)를 붙인 builder를 넘길 때 쓴다
    public TossPaymentGateway(RestClient.Builder builder, String baseUrl, String secretKey) {
        validateSecretKey(secretKey);
        this.restClient = builder
                .baseUrl(baseUrl)
                .defaultHeader(HttpHeaders.AUTHORIZATION, basicAuth(secretKey))
                .build();
    }

    @Override
    public String providerName() {
        return PROVIDER_NAME;
    }

    @Override
    public IssuedCard issueBillingKey(String customerKey, String authKey) {
        BillingResponse response = call(Operation.ISSUE, null, () -> restClient.post()
                .uri("/v1/billing/authorizations/issue")
                .contentType(MediaType.APPLICATION_JSON)
                .body(new IssueRequest(authKey, customerKey))
                .retrieve()
                .body(BillingResponse.class));
        if (response == null || !StringUtils.hasText(response.billingKey())) {
            log.error("토스 빌링키 발급 응답에 빌링키가 없습니다.");
            throw new PaymentGatewayUnavailableException();
        }
        Card card = response.card();
        return new IssuedCard(response.billingKey(), cardCompany(card), cardNumber(card));
    }

    @Override
    public ApprovedPayment payWithBillingKey(BillingPaymentRequest request) {
        PaymentResponse response = call(Operation.PAY, request.orderId(), () -> restClient.post()
                .uri("/v1/billing/{billingKey}", request.billingKey())
                .contentType(MediaType.APPLICATION_JSON)
                // 같은 주문번호 재요청이 두 번 결제되지 않도록 (토스는 15일간 같은 결과를 돌려준다)
                .header("Idempotency-Key", request.orderId())
                .body(new PayRequest(request.customerKey(), request.amount(), request.orderId(), request.orderName()))
                .retrieve()
                .body(PaymentResponse.class));
        if (response == null || !"DONE".equals(response.status())
                || response.paymentKey() == null || response.approvedAt() == null) {
            // 승인 여부를 확정할 수 없다. 부른 쪽이 READY로 두고 나중에 주문번호로 조회한다
            log.warn("토스 결제 응답이 완료 상태가 아닙니다. orderId={}, status={}",
                    request.orderId(), response == null ? null : response.status());
            throw new PaymentGatewayUnavailableException();
        }
        Card card = response.card();
        return new ApprovedPayment(response.paymentKey(), response.approvedAt(), cardCompany(card), cardNumber(card));
    }

    @Override
    public Optional<PaymentLookup> findPaymentByOrderId(String orderId) {
        PaymentResponse response;
        try {
            response = call(Operation.LOOKUP, orderId, () -> restClient.get()
                    .uri("/v1/payments/orders/{orderId}", orderId)
                    .retrieve()
                    .body(PaymentResponse.class));
        } catch (NotFoundPayment e) {
            return Optional.empty();
        }
        if (response == null || response.status() == null) {
            log.error("토스 결제 조회 응답에 상태가 없습니다. orderId={}", orderId);
            throw new PaymentGatewayUnavailableException();
        }
        Card card = response.card();
        int amount = response.totalAmount() == null ? 0 : response.totalAmount();
        return Optional.of(new PaymentLookup(response.paymentKey(), lookupStatus(response.status(), orderId),
                amount, response.approvedAt(), cardCompany(card), cardNumber(card)));
    }

    // 전액 취소 (cancelAmount 없이 보내면 전액). 응답은 취소된 결제 객체
    @Override
    public void cancelPayment(String providerPaymentKey, String orderId, String reason) {
        PaymentResponse response;
        try {
            response = call(Operation.CANCEL, orderId, () -> restClient.post()
                    .uri("/v1/payments/{paymentKey}/cancel", providerPaymentKey)
                    .contentType(MediaType.APPLICATION_JSON)
                    // 같은 주문의 취소 재요청이 두 번 처리되지 않도록. 결제 멱등키(orderId)와 겹치지 않게 앞을 붙인다
                    .header("Idempotency-Key", "cancel_" + orderId)
                    .body(new CancelRequest(reason))
                    .retrieve()
                    .body(PaymentResponse.class));
        } catch (AlreadyCanceled e) {
            log.info("이미 취소된 결제. orderId={}", orderId);
            return;
        }
        if (response == null || !"CANCELED".equals(response.status())) {
            // 취소가 끝났는지 확정할 수 없다. 부른 쪽이 나중에 주문번호로 조회한다
            log.warn("토스 결제 취소 응답이 취소 상태가 아닙니다. orderId={}, status={}",
                    orderId, response == null ? null : response.status());
            throw new PaymentGatewayUnavailableException();
        }
    }

    // 부분 취소 (cancelAmount를 보내면 그 금액만 취소). 응답은 결제 객체이고 이번 취소는 cancels 목록에 들어 있다
    // 같은 멱등키 재요청에는 토스가 첫 응답을 그대로 돌려주므로, 응답 안에서 이번 금액의 완료된 취소를 찾는다
    // 이미 전액 취소된 결제는 성공으로 보지 않는다 (우리 환불이 들어갔는지 알 수 없어 사람이 확인해야 한다)
    @Override
    public PartialCancelResult cancelPartially(PartialCancelRequest request) {
        String key = request.idempotencyKey();
        PaymentResponse response = call(Operation.PARTIAL_CANCEL, key, () -> restClient.post()
                .uri("/v1/payments/{paymentKey}/cancel", request.providerPaymentKey())
                .contentType(MediaType.APPLICATION_JSON)
                .header("Idempotency-Key", key)
                .body(new PartialCancelBody(request.reason(), request.cancelAmount()))
                .retrieve()
                .body(PaymentResponse.class));
        CancelResponse cancel = response == null ? null : findDoneCancel(response.cancels(), request.cancelAmount());
        if (cancel == null || !StringUtils.hasText(cancel.transactionKey())) {
            // 취소가 끝났는지 확정할 수 없다. 부른 쪽이 같은 멱등키로 다시 요청한다
            log.warn("토스 부분 취소 응답에서 완료된 취소를 찾지 못했습니다. idempotencyKey={}, status={}",
                    key, response == null ? null : response.status());
            throw new PaymentGatewayUnavailableException();
        }
        return new PartialCancelResult(cancel.transactionKey(), cancel.cancelAmount(), cancel.canceledAt());
    }

    // 뒤에서부터(최근 취소부터) 이번 금액으로 완료된 취소를 찾는다
    private static CancelResponse findDoneCancel(List<CancelResponse> cancels, int amount) {
        if (cancels == null) {
            return null;
        }
        for (int i = cancels.size() - 1; i >= 0; i--) {
            CancelResponse cancel = cancels.get(i);
            if (cancel != null && "DONE".equals(cancel.cancelStatus())
                    && cancel.cancelAmount() != null && cancel.cancelAmount() == amount) {
                return cancel;
            }
        }
        return null;
    }

    @Override
    public void deleteBillingKey(String billingKey) {
        try {
            call(Operation.DELETE, null, () -> restClient.delete()
                    .uri("/v1/billing/{billingKey}", billingKey)
                    .retrieve()
                    .toBodilessEntity());
        } catch (AlreadyRemoved e) {
            // 이미 지워진 상태와 같으므로 성공
        }
    }

    // 토스 호출 한 번. 실패를 거절·결과 모름으로 나눈다
    private <T> T call(Operation operation, String orderId, TossCall<T> tossCall) {
        try {
            return tossCall.run();
        } catch (RestClientResponseException e) {
            throw translate(operation, orderId, e);
        } catch (ResourceAccessException e) {
            // 연결 실패·시간 초과. 결제라면 실제로는 승인됐을 수 있다
            log.warn("토스 호출 실패(연결·시간 초과). operation={}, orderId={}, cause={}",
                    operation, orderId, rootCauseName(e));
            throw new PaymentGatewayUnavailableException();
        } catch (RestClientException e) {
            // 응답 본문을 읽지 못함 등
            log.error("토스 응답 처리 실패. operation={}, orderId={}, cause={}",
                    operation, orderId, rootCauseName(e));
            throw new PaymentGatewayUnavailableException();
        }
    }

    private RuntimeException translate(Operation operation, String orderId, RestClientResponseException e) {
        int status = e.getStatusCode().value();
        ErrorBody error = readErrorBody(e);
        String code = error == null ? null : error.code();
        String message = error == null ? null : error.message();

        if (ALREADY_REMOVED_BILLING_KEY.equals(code)) {
            if (operation == Operation.DELETE) {
                return new AlreadyRemoved();
            }
            if (operation == Operation.PAY) {
                log.warn("지워진 빌링키로 결제 시도. orderId={}", orderId);
                return new PaymentDeclinedException(code, message);
            }
        }
        if (operation == Operation.LOOKUP && NOT_FOUND_PAYMENT.equals(code)) {
            return new NotFoundPayment();
        }
        if (operation == Operation.CANCEL || operation == Operation.PARTIAL_CANCEL) {
            if (ALREADY_CANCELED_CODES.contains(code)) {
                if (operation == Operation.CANCEL) {
                    return new AlreadyCanceled();
                }
                log.error("이미 전액 취소된 결제의 부분 취소(사람 확인 필요). idempotencyKey={}, code={}", orderId, code);
                return new PaymentCancelRejectedException(code, message);
            }
            if (status >= 400 && status < 500 && CANCEL_REJECT_CODES.contains(code)) {
                log.error("토스 결제 취소 거절(사람 확인 필요). orderId={}, status={}, code={}, message={}",
                        orderId, status, code, message);
                return new PaymentCancelRejectedException(code, message);
            }
        }
        if (status >= 400 && status < 500 && DECLINE_CODES.contains(code)) {
            log.info("토스 카드 거절. operation={}, orderId={}, code={}", operation, orderId, code);
            return new PaymentDeclinedException(code, message);
        }
        if (status >= 500 || RETRYABLE_CODES.contains(code)) {
            log.warn("토스 일시 오류. operation={}, orderId={}, status={}, code={}", operation, orderId, status, code);
            return new PaymentGatewayUnavailableException();
        }
        // 잘못된 시크릿 키, 요청 형식 오류 등. 사용자가 다시 해도 안 되므로 서버에서 고쳐야 한다
        log.error("토스 요청 오류(서버 설정·코드 확인 필요). operation={}, orderId={}, status={}, code={}, message={}",
                operation, orderId, status, code, message);
        return new PaymentGatewayUnavailableException();
    }

    private ErrorBody readErrorBody(RestClientResponseException e) {
        try {
            return e.getResponseBodyAs(ErrorBody.class);
        } catch (RuntimeException parseFailure) {
            return null;   // 본문이 JSON이 아님 (프록시 오류 페이지 등)
        }
    }

    // 토스 결제 상태 → 우리 조회 상태
    // https://docs.tosspayments.com/reference#payment-객체 status
    private PaymentLookup.Status lookupStatus(String status, String orderId) {
        return switch (status) {
            case "DONE" -> PaymentLookup.Status.APPROVED;
            case "CANCELED", "PARTIAL_CANCELED" -> PaymentLookup.Status.CANCELED;
            case "ABORTED", "EXPIRED" -> PaymentLookup.Status.FAILED;
            case "READY", "IN_PROGRESS", "WAITING_FOR_DEPOSIT" -> PaymentLookup.Status.IN_PROGRESS;
            default -> {
                log.warn("알 수 없는 토스 결제 상태. orderId={}, status={}", orderId, status);
                yield PaymentLookup.Status.IN_PROGRESS;
            }
        };
    }

    private static String cardCompany(Card card) {
        return card == null ? null : TossCardCompany.nameOf(card.issuerCode());
    }

    private static String cardNumber(Card card) {
        return card == null ? null : card.number();
    }

    private static void validateSecretKey(String secretKey) {
        if (!StringUtils.hasText(secretKey)) {
            throw new IllegalStateException("PAYMENT_GATEWAY=toss 일 때는 TOSS_SECRET_KEY 환경변수가 필요합니다.");
        }
        if (secretKey.startsWith("test_gsk") || secretKey.startsWith("live_gsk")) {
            throw new IllegalStateException(
                    "TOSS_SECRET_KEY는 API 개별 연동 키(test_sk_·live_sk_)여야 합니다. 결제위젯 키로는 주문번호 조회가 안 됩니다.");
        }
    }

    // 토스 인증: "시크릿키:"를 Base64로 인코딩 (비밀번호 없음)
    private static String basicAuth(String secretKey) {
        String token = Base64.getEncoder().encodeToString((secretKey + ":").getBytes(StandardCharsets.UTF_8));
        return "Basic " + token;
    }

    private static SimpleClientHttpRequestFactory requestFactory(Duration connectTimeout, Duration readTimeout) {
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(connectTimeout);
        factory.setReadTimeout(readTimeout);
        return factory;
    }

    private static String rootCauseName(Throwable e) {
        Throwable cause = e;
        while (cause.getCause() != null) {
            cause = cause.getCause();
        }
        return cause.getClass().getSimpleName();
    }

    private enum Operation { ISSUE, PAY, LOOKUP, CANCEL, PARTIAL_CANCEL, DELETE }

    @FunctionalInterface
    private interface TossCall<T> {
        T run();
    }

    // translate 안에서만 쓰는 신호. 호출부가 받아서 정상 흐름으로 바꾼다
    private static final class AlreadyRemoved extends RuntimeException {
        AlreadyRemoved() {
            super(null, null, false, false);
        }
    }

    private static final class NotFoundPayment extends RuntimeException {
        NotFoundPayment() {
            super(null, null, false, false);
        }
    }

    private static final class AlreadyCanceled extends RuntimeException {
        AlreadyCanceled() {
            super(null, null, false, false);
        }
    }

    // 토스 요청·응답 본문. 필요한 필드만 받고 나머지는 무시한다
    private record IssueRequest(String authKey, String customerKey) {
    }

    private record PayRequest(String customerKey, int amount, String orderId, String orderName) {
    }

    private record CancelRequest(String cancelReason) {
    }

    private record PartialCancelBody(String cancelReason, int cancelAmount) {
    }

    private record BillingResponse(String billingKey, Card card) {
    }

    private record PaymentResponse(String paymentKey, String status, OffsetDateTime approvedAt,
                                   Integer totalAmount, Card card, List<CancelResponse> cancels) {
    }

    // 결제 객체의 cancels 항목 (취소 한 번)
    private record CancelResponse(String transactionKey, Integer cancelAmount, OffsetDateTime canceledAt,
                                  String cancelStatus) {
    }

    private record Card(String issuerCode, String number) {
    }

    private record ErrorBody(String code, String message) {
    }
}
