package com.peachfive.peachtalk.subscription;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.peachfive.peachtalk.subscription.dto.ApprovedPayment;
import com.peachfive.peachtalk.subscription.dto.BillingPaymentRequest;
import com.peachfive.peachtalk.subscription.dto.PaymentLookup;
import com.peachfive.peachtalk.subscription.entity.AutoRenewal;
import com.peachfive.peachtalk.subscription.entity.BillingKey;
import com.peachfive.peachtalk.subscription.entity.Payment;
import com.peachfive.peachtalk.subscription.entity.PaymentCustomer;
import com.peachfive.peachtalk.subscription.entity.Subscription;
import com.peachfive.peachtalk.subscription.repository.AutoRenewalRepository;
import com.peachfive.peachtalk.subscription.repository.BillingKeyRepository;
import com.peachfive.peachtalk.subscription.repository.PaymentCustomerRepository;
import com.peachfive.peachtalk.subscription.repository.PaymentRepository;
import com.peachfive.peachtalk.subscription.repository.SubscriptionRepository;
import com.peachfive.peachtalk.subscription.service.FirstPaymentRecoveryService;
import com.peachfive.peachtalk.subscription.service.FirstPaymentRecoveryService.Outcome;
import com.peachfive.peachtalk.subscription.service.TossPaymentGateway;
import com.peachfive.peachtalk.user.entity.Member;
import com.peachfive.peachtalk.user.repository.MemberRepository;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.temporal.ChronoUnit;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * 첫 결제 결과 복구를 실제 토스페이먼츠 테스트 서버로 확인하는 테스트 (S15P31C109-233 완료 기준: 토스 테스트 모드 확인).
 * FirstPaymentRecoveryTest의 핵심 흐름(승인 복구·이중 결제 취소)을 가짜 연결부 대신 토스 테스트 키로 돌린다.
 * 키가 있을 때만 돈다. 없으면 건너뛰므로 CI·평소 ./mvnw test에는 영향이 없다.
 * 테스트 키라 실제 돈은 나가지 않는다. 승인될 때마다 토스 테스트 상점에 Pro 가격만큼 결제 기록이 남는다.
 *
 * 연결부는 SubscriptionRenewalLiveTest의 LiveGateway를 같이 쓴다 (값도 같다: 환경변수 먼저, 없으면 api/.env)
 * "토스에서는 승인됐지만 우리는 모름"은 READY 주문의 주문번호로 토스에 직접 결제해 두는 것으로 만든다
 */
@SpringBootTest
@Import(SubscriptionRenewalLiveTest.LiveGatewayConfig.class)
class FirstPaymentRecoveryLiveTest {

    private static final Map<String, String> DOT_ENV = readDotEnv(Path.of(".env"));
    private static final String SECRET_KEY = value("TOSS_SECRET_KEY");
    private static final String BILLING_KEY = value("TOSS_TEST_BILLING_KEY");
    private static final String CUSTOMER_KEY = value("TOSS_TEST_CUSTOMER_KEY");
    private static final String KEY_PATTERN = "[A-Za-z0-9_\\-=+/.]+";

    @Autowired private FirstPaymentRecoveryService recoveryService;
    @Autowired private SubscriptionRenewalLiveTest.LiveGateway liveGateway;
    @Autowired private MemberRepository memberRepository;
    @Autowired private PaymentCustomerRepository paymentCustomerRepository;
    @Autowired private SubscriptionRepository subscriptionRepository;
    @Autowired private PaymentRepository paymentRepository;
    @Autowired private BillingKeyRepository billingKeyRepository;
    @Autowired private AutoRenewalRepository autoRenewalRepository;
    @Autowired private JdbcTemplate jdbcTemplate;

    private Long memberId;

    @BeforeAll
    static void requireTestKeys() {
        assumeTrue(SECRET_KEY != null && SECRET_KEY.startsWith("test_sk_") && SECRET_KEY.matches(KEY_PATTERN),
                "TOSS_SECRET_KEY(test_sk_)가 없어 실제 토스 복구 테스트를 건너뜁니다.");
        assumeTrue(BILLING_KEY != null && BILLING_KEY.matches(KEY_PATTERN)
                        && CUSTOMER_KEY != null && CUSTOMER_KEY.matches(KEY_PATTERN),
                "TOSS_TEST_BILLING_KEY·TOSS_TEST_CUSTOMER_KEY가 없어 실제 토스 복구 테스트를 건너뜁니다.");
    }

    @BeforeEach
    void setUp() {
        // customer_key는 UNIQUE라, 로컬 DB에 같은 테스트 키를 쓰는 회원이 있으면 만들 수 없다
        Integer used = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM payment_customers WHERE customer_key = ?", Integer.class, CUSTOMER_KEY);
        assumeTrue(used != null && used == 0,
                "로컬 DB에 TOSS_TEST_CUSTOMER_KEY를 쓰는 회원이 이미 있어 건너뜁니다.");
        liveGateway.use(SubscriptionRenewalLiveTest.LiveGateway.Mode.NORMAL);
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        memberId = memberRepository.saveAndFlush(new Member("recover-live-" + suffix + "@example.com",
                "not-used", "rv" + suffix, LocalDate.of(2001, 3, 14), null)).getId();
        subscriptionRepository.saveAndFlush(Subscription.free(memberId));
        paymentCustomerRepository.saveAndFlush(new PaymentCustomer(memberId, CUSTOMER_KEY));
    }

    @AfterEach
    void cleanUp() {
        if (memberId == null) {
            return;
        }
        jdbcTemplate.update("DELETE FROM subscriptions WHERE member_id = ?", memberId);
        jdbcTemplate.update("DELETE FROM payments WHERE member_id = ?", memberId);
        jdbcTemplate.update("DELETE FROM auto_renewals WHERE member_id = ?", memberId);
        jdbcTemplate.update("DELETE FROM billing_keys WHERE member_id = ?", memberId);
        jdbcTemplate.update("DELETE FROM payment_customers WHERE member_id = ?", memberId);
        jdbcTemplate.update("DELETE FROM members WHERE id = ?", memberId);
    }

    // ===== 도우미 =====

    private int proPrice() {
        Integer price = jdbcTemplate.queryForObject("SELECT monthly_price FROM plans WHERE code = 'PRO'", Integer.class);
        return price == null ? 0 : price;
    }

    // 주문 후 41분 지난 READY 첫 결제
    private Payment givenStaleOrder() {
        Payment order = paymentRepository.saveAndFlush(new Payment(memberId,
                "ord_" + UUID.randomUUID().toString().replace("-", ""), TossPaymentGateway.PROVIDER_NAME, "PRO", proPrice()));
        jdbcTemplate.update("UPDATE payments SET created_at = now() - interval '41 minutes' WHERE id = ?", order.getId());
        return order;
    }

    // 그 주문번호로 토스에서 실제 결제 (우리 DB는 READY 그대로)
    private ApprovedPayment paidOnToss(Payment order) {
        return liveGateway.normal().payWithBillingKey(new BillingPaymentRequest(BILLING_KEY, CUSTOMER_KEY,
                order.getOrderId(), "피치톡 Pro 1개월", order.getAmount()));
    }

    private Payment reload(Payment payment) {
        return paymentRepository.findById(payment.getId()).orElseThrow();
    }

    private List<AutoRenewal> contracts() {
        return autoRenewalRepository.findAll().stream().filter(c -> c.isOwnedBy(memberId)).toList();
    }

    // ===== 실제 토스 =====

    @Test
    void approvedOnToss_recoveredWithSavedCard() {
        // 저장 카드: 결제에 쓴 테스트 빌링키. 카드사·번호는 토스 결제 응답 그대로 (발급 응답과 같은 형식)
        Payment order = givenStaleOrder();
        ApprovedPayment paid = paidOnToss(order);
        BillingKey card = billingKeyRepository.saveAndFlush(
                new BillingKey(memberId, BILLING_KEY, paid.cardCompany(), paid.cardMaskedNumber()));

        assertThat(recoveryService.process(order.getId())).isEqualTo(Outcome.RECOVERED);
        assertThat(recoveryService.process(order.getId())).isEqualTo(Outcome.SKIPPED);

        Payment after = reload(order);
        assertThat(after.getStatus().name()).isEqualTo("APPROVED");
        assertThat(after.getProviderPaymentKey()).isEqualTo(paid.providerPaymentKey());
        List<AutoRenewal> contracts = contracts();
        assertThat(contracts).hasSize(1);
        assertThat(contracts.get(0).getStatus().name()).isEqualTo("ACTIVE");
        assertThat(contracts.get(0).getBillingKeyId()).isEqualTo(card.getId());
        // 토스 결제는 그대로 승인 상태
        assertThat(liveGateway.normal().findPaymentByOrderId(order.getOrderId()).orElseThrow().isApproved()).isTrue();
    }

    @Test
    void duplicateOnToss_isCanceledOnToss() {
        // 이미 다른 주문으로 구독 중인 회원
        BillingKey card = billingKeyRepository.saveAndFlush(new BillingKey(memberId, BILLING_KEY, "테스트", "1234****"));
        OffsetDateTime start = OffsetDateTime.now().truncatedTo(ChronoUnit.MICROS);
        AutoRenewal existing = autoRenewalRepository.saveAndFlush(
                AutoRenewal.start(memberId, "PRO", card.getId(), start, start.plusMonths(1)));
        Payment order = givenStaleOrder();
        ApprovedPayment paid = paidOnToss(order);

        assertThat(recoveryService.process(order.getId())).isEqualTo(Outcome.CANCELED);

        Payment after = reload(order);
        assertThat(after.getStatus().name()).isEqualTo("CANCELED");
        assertThat(after.getFailureCode()).isEqualTo("DUPLICATE_CANCELED");
        assertThat(after.getProviderPaymentKey()).isEqualTo(paid.providerPaymentKey());
        PaymentLookup onToss = liveGateway.normal().findPaymentByOrderId(order.getOrderId()).orElseThrow();
        assertThat(onToss.status()).isEqualTo(PaymentLookup.Status.CANCELED);
        assertThat(contracts()).hasSize(1);
        assertThat(contracts().get(0).getId()).isEqualTo(existing.getId());
    }

    @Test
    void notPaidOnToss_isFailed() {
        Payment order = givenStaleOrder();

        assertThat(recoveryService.process(order.getId())).isEqualTo(Outcome.FAILED);

        assertThat(reload(order).getFailureCode()).isEqualTo("FIRST_PAYMENT_NOT_PAID");
    }

    // ===== 값 읽기 (TossPaymentGatewayLiveTest와 같다) =====

    private static String value(String name) {
        String fromEnv = System.getenv(name);
        if (fromEnv != null && !fromEnv.isBlank()) {
            return fromEnv.trim();
        }
        String fromFile = DOT_ENV.get(name);
        return fromFile == null || fromFile.isBlank() ? null : fromFile;
    }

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
}
