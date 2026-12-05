package com.peachfive.peachtalk.subscription;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.peachfive.peachtalk.subscription.dto.ApprovedPayment;
import com.peachfive.peachtalk.subscription.dto.BillingPaymentRequest;
import com.peachfive.peachtalk.subscription.dto.IssuedCard;
import com.peachfive.peachtalk.subscription.dto.PartialCancelRequest;
import com.peachfive.peachtalk.subscription.dto.PartialCancelResult;
import com.peachfive.peachtalk.subscription.dto.PaymentLookup;
import com.peachfive.peachtalk.subscription.exception.PaymentCancelRejectedException;
import com.peachfive.peachtalk.subscription.exception.PaymentDeclinedException;
import com.peachfive.peachtalk.subscription.service.TossPaymentGateway;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

/**
 * 실제 토스페이먼츠 테스트 서버를 부르는 테스트 (S15P31C109-223 완료 기준: 토스 테스트 키로 실제 호출).
 * 테스트 키(test_sk_)와 빌링키가 있을 때만 돈다. 없으면 건너뛰므로 CI·평소 ./mvnw test에는 영향이 없다.
 * 테스트 키라 실제 돈은 나가지 않는다. 결제할 때마다 토스 테스트 상점에 4,900원 결제 기록이 남는다.
 *
 * 값은 환경변수에서 먼저 읽고, 없으면 backend/.env에서 읽는다 (.env는 git에 올라가지 않는다)
 * - TOSS_SECRET_KEY: API 개별 연동 테스트 시크릿 키 (test_sk_로 시작)
 * - TOSS_TEST_BILLING_KEY, TOSS_TEST_CUSTOMER_KEY: 미리 발급해 둔 테스트 빌링키와 발급할 때 쓴 customerKey (짝이 맞아야 함)
 * - TOSS_TEST_AUTH_KEY (선택): 카드 등록창에서 받은 authKey. 있으면 빌링키 발급도 확인한다 (한 번만 쓸 수 있음)
 * - TOSS_TEST_DELETE_BILLING_KEY=true (선택): 빌링키 삭제까지 확인한다. 위 빌링키는 다시 못 쓰게 된다
 */
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class TossPaymentGatewayLiveTest {

    private static final String BASE_URL = "https://api.tosspayments.com";
    private static final Map<String, String> DOT_ENV = readDotEnv(Path.of(".env"));
    private static final String SECRET_KEY = value("TOSS_SECRET_KEY");
    private static final String BILLING_KEY = value("TOSS_TEST_BILLING_KEY");
    private static final String CUSTOMER_KEY = value("TOSS_TEST_CUSTOMER_KEY");
    private static final int AMOUNT = 4900;

    // 키 모양의 값(영문·숫자·기호)만 받는다. .env.example의 "test_sk_실제키" 같은 자리표시 값으로는 돌지 않게
    private static final String KEY_PATTERN = "[A-Za-z0-9_\\-=+/.]+";

    @BeforeAll
    static void requireTestKeys() {
        assumeTrue(SECRET_KEY != null && SECRET_KEY.startsWith("test_sk_") && SECRET_KEY.matches(KEY_PATTERN),
                "TOSS_SECRET_KEY(test_sk_)가 없어 실제 토스 호출 테스트를 건너뜁니다.");
        assumeTrue(BILLING_KEY != null && BILLING_KEY.matches(KEY_PATTERN)
                        && CUSTOMER_KEY != null && CUSTOMER_KEY.matches(KEY_PATTERN),
                "TOSS_TEST_BILLING_KEY·TOSS_TEST_CUSTOMER_KEY가 없어 실제 토스 호출 테스트를 건너뜁니다.");
    }

    // 환경변수가 먼저, 없으면 .env
    private static String value(String name) {
        String fromEnv = System.getenv(name);
        if (fromEnv != null && !fromEnv.isBlank()) {
            return fromEnv.trim();
        }
        String fromFile = DOT_ENV.get(name);
        return fromFile == null || fromFile.isBlank() ? null : fromFile;
    }

    // KEY=VALUE 줄만 읽는다. 빈 줄·#주석은 건너뛰고, 값 양쪽 따옴표는 뗀다. 파일이 없으면 빈 값
    private static Map<String, String> readDotEnv(Path path) {
        Map<String, String> values = new HashMap<>();
        if (!Files.exists(path)) {
            return values;
        }
        try {
            for (String line : Files.readAllLines(path, StandardCharsets.UTF_8)) {
                String trimmed = line.trim();
                int eq = trimmed.indexOf('=');
                if (trimmed.isEmpty() || trimmed.startsWith("#") || eq <= 0) {
                    continue;
                }
                String value = trimmed.substring(eq + 1).trim();
                if (value.length() >= 2 && (value.startsWith("\"") && value.endsWith("\"")
                        || value.startsWith("'") && value.endsWith("'"))) {
                    value = value.substring(1, value.length() - 1);
                }
                values.put(trimmed.substring(0, eq).trim(), value);
            }
        } catch (IOException e) {
            return values;
        }
        return values;
    }

    private static TossPaymentGateway gateway(RestClient.Builder builder) {
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(Duration.ofSeconds(3));
        factory.setReadTimeout(Duration.ofSeconds(60));
        return new TossPaymentGateway(builder.requestFactory(factory), BASE_URL, SECRET_KEY);
    }

    private static TossPaymentGateway gateway() {
        return gateway(RestClient.builder());
    }

    private static BillingPaymentRequest payRequest(String orderId) {
        return new BillingPaymentRequest(BILLING_KEY, CUSTOMER_KEY, orderId, "Pro 1개월", AMOUNT);
    }

    // 토스 orderId 규칙: 영문·숫자·-·_, 6~64자
    private static String newOrderId() {
        return "live_" + UUID.randomUUID().toString().replace("-", "");
    }

    @Test
    @Order(1)
    void issueBillingKey_withAuthKeyFromCardWindow() {
        String authKey = value("TOSS_TEST_AUTH_KEY");
        assumeTrue(authKey != null && authKey.matches(KEY_PATTERN), "TOSS_TEST_AUTH_KEY가 없어 발급 확인을 건너뜁니다.");

        IssuedCard card = gateway().issueBillingKey(CUSTOMER_KEY, authKey);

        assertThat(card.billingKey()).isNotBlank();
        assertThat(card.cardCompany()).isNotBlank();
        assertThat(card.cardMaskedNumber()).contains("*");
        issuedCard = card;   // 카드 형식 비교 테스트(@Order(10))에서 쓴다
    }

    // 이번 실행에서 authKey로 발급한 카드 (TOSS_TEST_AUTH_KEY가 없으면 null)
    private static IssuedCard issuedCard;

    @Test
    @Order(2)
    void pay_thenSameOrderIdAgain_thenLookup() {
        TossPaymentGateway gateway = gateway();
        String orderId = newOrderId();

        ApprovedPayment first = gateway.payWithBillingKey(payRequest(orderId));
        ApprovedPayment again = gateway.payWithBillingKey(payRequest(orderId));
        PaymentLookup lookup = gateway.findPaymentByOrderId(orderId).orElseThrow();

        assertThat(first.providerPaymentKey()).isNotBlank();
        assertThat(first.approvedAt()).isNotNull();
        assertThat(first.cardCompany()).isNotBlank().isNotEqualTo("기타 카드");
        // 멱등키: 같은 주문번호는 한 번만 결제되고 같은 결과가 온다
        assertThat(again.providerPaymentKey()).isEqualTo(first.providerPaymentKey());
        assertThat(lookup.isApproved()).isTrue();
        assertThat(lookup.amount()).isEqualTo(AMOUNT);
        assertThat(lookup.providerPaymentKey()).isEqualTo(first.providerPaymentKey());
    }

    @Test
    @Order(3)
    void lookup_unknownOrderId_isEmpty() {
        assertThat(gateway().findPaymentByOrderId(newOrderId())).isEmpty();
    }

    @Test
    @Order(4)
    void pay_declined_reproducedWithTestHeader() {
        // 토스 테스트 키 전용 헤더: 지정한 에러를 그대로 돌려준다 (라이브 키에서는 무시됨)
        TossPaymentGateway declining = gateway(RestClient.builder()
                .defaultHeader("TossPayments-Test-Code", "REJECT_CARD_PAYMENT"));

        assertThatThrownBy(() -> declining.payWithBillingKey(payRequest(newOrderId())))
                .isInstanceOfSatisfying(PaymentDeclinedException.class,
                        e -> assertThat(e.getProviderCode()).isEqualTo("REJECT_CARD_PAYMENT"));
    }

    // ===== 결제 취소 (S15P31C109-233) =====

    @Test
    @Order(6)
    void pay_thenCancel_lookupIsCanceled_andCancelAgainSucceeds() {
        TossPaymentGateway gateway = gateway();
        String orderId = newOrderId();
        ApprovedPayment paid = gateway.payWithBillingKey(payRequest(orderId));

        gateway.cancelPayment(paid.providerPaymentKey(), orderId, "중복 결제 자동 취소");

        PaymentLookup lookup = gateway.findPaymentByOrderId(orderId).orElseThrow();
        assertThat(lookup.status()).isEqualTo(PaymentLookup.Status.CANCELED);
        assertThat(lookup.providerPaymentKey()).isEqualTo(paid.providerPaymentKey());
        assertThat(lookup.amount()).isEqualTo(AMOUNT);
        // 같은 멱등키(cancel_주문번호)로 다시 취소: 토스가 같은 응답을 돌려준다 → 성공
        gateway.cancelPayment(paid.providerPaymentKey(), orderId, "중복 결제 자동 취소");
    }

    @Test
    @Order(7)
    void cancelAlreadyCanceledPayment_withNewIdempotencyKey_isSuccess() {
        TossPaymentGateway gateway = gateway();
        String orderId = newOrderId();
        ApprovedPayment paid = gateway.payWithBillingKey(payRequest(orderId));
        gateway.cancelPayment(paid.providerPaymentKey(), orderId, "중복 결제 자동 취소");

        // 주문번호 인자는 멱등키에만 쓰인다. 다른 값을 넘겨 멱등키를 바꾸면 토스가 "이미 취소된 결제" 오류를 준다
        // → 연결부가 성공으로 본다 (ALREADY_CANCELED_CODES 확인)
        gateway.cancelPayment(paid.providerPaymentKey(), newOrderId(), "중복 결제 자동 취소");
    }

    @Test
    @Order(8)
    void cancelUnknownPaymentKey_isRejected() {
        assertThatThrownBy(() -> gateway().cancelPayment("tviva_not_exist_" + UUID.randomUUID().toString().replace("-", ""),
                newOrderId(), "중복 결제 자동 취소"))
                .isInstanceOfSatisfying(PaymentCancelRejectedException.class,
                        e -> assertThat(e.getProviderCode()).isEqualTo("NOT_FOUND_PAYMENT"));
    }

    @Test
    @Order(9)
    void cancelRejected_reproducedWithTestHeader() {
        TossPaymentGateway rejecting = gateway(RestClient.builder()
                .defaultHeader("TossPayments-Test-Code", "NOT_CANCELABLE_PAYMENT"));
        TossPaymentGateway gateway = gateway();
        String orderId = newOrderId();
        ApprovedPayment paid = gateway.payWithBillingKey(payRequest(orderId));

        assertThatThrownBy(() -> rejecting.cancelPayment(paid.providerPaymentKey(), orderId, "중복 결제 자동 취소"))
                .isInstanceOfSatisfying(PaymentCancelRejectedException.class,
                        e -> assertThat(e.getProviderCode()).isEqualTo("NOT_CANCELABLE_PAYMENT"));
        // 남은 테스트 결제는 정리한다 (멱등키를 바꿔 실제로 취소)
        gateway.cancelPayment(paid.providerPaymentKey(), newOrderId(), "테스트 정리");
    }

    // ===== 부분 취소 (S15P31C109-385: 테스트 키·빌링 결제에서 부분 취소가 되는지 확인) =====

    private static String newRefundKey() {
        return "refund_" + UUID.randomUUID().toString().replace("-", "");
    }

    @Test
    @Order(12)
    void pay_thenPartialCancel_thenSameKeyAgain_returnsSameTransaction() {
        TossPaymentGateway gateway = gateway();
        String orderId = newOrderId();
        ApprovedPayment paid = gateway.payWithBillingKey(payRequest(orderId));
        String refundKey = newRefundKey();
        PartialCancelRequest request = new PartialCancelRequest(paid.providerPaymentKey(), 1000, refundKey, "즉시 해지 남은 기간 환불");

        PartialCancelResult first = gateway.cancelPartially(request);
        PartialCancelResult again = gateway.cancelPartially(request);

        assertThat(first.transactionKey()).isNotBlank();
        assertThat(first.cancelAmount()).isEqualTo(1000);
        assertThat(first.canceledAt()).isNotNull();
        // 멱등키: 같은 키로 다시 보내도 한 번만 취소되고 같은 거래가 온다
        assertThat(again.transactionKey()).isEqualTo(first.transactionKey());
        // 남은 3,900원을 새 키로 한 번 더 부분 취소할 수 있다 (= 실제로 1,000원만 취소됐다) → 테스트 결제 정리도 겸한다
        PartialCancelResult rest = gateway.cancelPartially(
                new PartialCancelRequest(paid.providerPaymentKey(), AMOUNT - 1000, newRefundKey(), "테스트 정리"));
        assertThat(rest.transactionKey()).isNotEqualTo(first.transactionKey());
    }

    @Test
    @Order(13)
    void partialCancel_overRemainingAmount_isRejected() {
        TossPaymentGateway gateway = gateway();
        String orderId = newOrderId();
        ApprovedPayment paid = gateway.payWithBillingKey(payRequest(orderId));
        gateway.cancelPartially(new PartialCancelRequest(paid.providerPaymentKey(), 4000, newRefundKey(), "즉시 해지 남은 기간 환불"));

        // 남은 900원보다 많이 취소: 토스가 어떤 코드로 거절하는지 확인한다 (거절로 분류되지 않으면 이 테스트가 실패한다)
        assertThatThrownBy(() -> gateway.cancelPartially(
                new PartialCancelRequest(paid.providerPaymentKey(), 901, newRefundKey(), "즉시 해지 남은 기간 환불")))
                .isInstanceOfSatisfying(PaymentCancelRejectedException.class,
                        e -> assertThat(e.getProviderCode()).isEqualTo("NOT_CANCELABLE_AMOUNT"));
        // 남은 900원 정리. 부분 취소한 결제는 전액 취소(cancelPayment)로 남은 금액을 취소해도
        // 토스가 PARTIAL_CANCELED로 답해 cancelPayment가 결과 모름으로 본다 (2026-11-13 테스트 키로 확인) → 부분 취소로 정리
        gateway.cancelPartially(new PartialCancelRequest(paid.providerPaymentKey(), AMOUNT - 4000, newRefundKey(), "테스트 정리"));
    }

    @Test
    @Order(14)
    void partialCancel_afterFullCancel_isRejected() {
        TossPaymentGateway gateway = gateway();
        String orderId = newOrderId();
        ApprovedPayment paid = gateway.payWithBillingKey(payRequest(orderId));
        gateway.cancelPayment(paid.providerPaymentKey(), orderId, "테스트 정리");

        assertThatThrownBy(() -> gateway.cancelPartially(
                new PartialCancelRequest(paid.providerPaymentKey(), 1000, newRefundKey(), "즉시 해지 남은 기간 환불")))
                .isInstanceOf(PaymentCancelRejectedException.class);
    }

    // 첫 결제 복구는 토스 조회의 카드사·마스킹 번호로 회원 카드를 찾는다
    // → 빌링키 발급 응답과 결제 조회 응답의 형식이 같아야 한다 (같은 카드를 다르게 적으면 카드를 못 찾는다)
    @Test
    @Order(10)
    void lookupCard_matchesIssuedCardFormat() {
        assumeTrue(issuedCard != null, "이번 실행에서 발급한 카드가 없어(TOSS_TEST_AUTH_KEY 없음) 형식 비교를 건너뜁니다.");
        TossPaymentGateway gateway = gateway();
        String orderId = newOrderId();
        ApprovedPayment paid = gateway.payWithBillingKey(
                new BillingPaymentRequest(issuedCard.billingKey(), CUSTOMER_KEY, orderId, "Pro 1개월", AMOUNT));

        PaymentLookup lookup = gateway.findPaymentByOrderId(orderId).orElseThrow();
        assertThat(lookup.cardCompany()).isEqualTo(issuedCard.cardCompany());
        assertThat(lookup.cardMaskedNumber()).isEqualTo(issuedCard.cardMaskedNumber());
        gateway.cancelPayment(paid.providerPaymentKey(), orderId, "테스트 정리");
    }

    // 결제 응답과 결제 조회 응답의 카드 형식이 같은지 (authKey 없이도 확인할 수 있는 부분)
    @Test
    @Order(11)
    void lookupCard_matchesPayResponseCard() {
        TossPaymentGateway gateway = gateway();
        String orderId = newOrderId();
        ApprovedPayment paid = gateway.payWithBillingKey(payRequest(orderId));

        PaymentLookup lookup = gateway.findPaymentByOrderId(orderId).orElseThrow();
        assertThat(lookup.cardCompany()).isEqualTo(paid.cardCompany());
        assertThat(lookup.cardMaskedNumber()).isEqualTo(paid.cardMaskedNumber()).contains("*");
        gateway.cancelPayment(paid.providerPaymentKey(), orderId, "테스트 정리");
    }

    // 빌링키를 지우므로 마지막에 돈다
    @Test
    @Order(99)
    void delete_thenPayIsDeclined_thenDeleteAgainSucceeds() {
        assumeTrue("true".equals(value("TOSS_TEST_DELETE_BILLING_KEY")),
                "TOSS_TEST_DELETE_BILLING_KEY=true가 아니어서 삭제 확인을 건너뜁니다.");
        TossPaymentGateway gateway = gateway();

        gateway.deleteBillingKey(BILLING_KEY);

        assertThatThrownBy(() -> gateway.payWithBillingKey(payRequest(newOrderId())))
                .isInstanceOfSatisfying(PaymentDeclinedException.class,
                        e -> assertThat(e.getProviderCode()).isEqualTo("ALREADY_REMOVED_BILLING_KEY"));
        gateway.deleteBillingKey(BILLING_KEY);   // 이미 지운 키여도 예외 없음
    }
}
