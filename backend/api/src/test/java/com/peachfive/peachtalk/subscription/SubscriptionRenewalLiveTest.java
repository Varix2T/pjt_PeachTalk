package com.peachfive.peachtalk.subscription;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.peachfive.peachtalk.subscription.dto.ApprovedPayment;
import com.peachfive.peachtalk.subscription.dto.BillingPaymentRequest;
import com.peachfive.peachtalk.subscription.dto.IssuedCard;
import com.peachfive.peachtalk.subscription.dto.PartialCancelRequest;
import com.peachfive.peachtalk.subscription.dto.PartialCancelResult;
import com.peachfive.peachtalk.subscription.dto.PaymentLookup;
import com.peachfive.peachtalk.subscription.entity.AutoRenewal;
import com.peachfive.peachtalk.subscription.entity.BillingKey;
import com.peachfive.peachtalk.subscription.entity.Payment;
import com.peachfive.peachtalk.subscription.entity.PaymentCustomer;
import com.peachfive.peachtalk.subscription.entity.Subscription;
import com.peachfive.peachtalk.subscription.exception.PaymentGatewayUnavailableException;
import com.peachfive.peachtalk.subscription.repository.AutoRenewalRepository;
import com.peachfive.peachtalk.subscription.repository.BillingKeyRepository;
import com.peachfive.peachtalk.subscription.repository.PaymentCustomerRepository;
import com.peachfive.peachtalk.subscription.repository.PaymentRepository;
import com.peachfive.peachtalk.subscription.repository.SubscriptionRepository;
import com.peachfive.peachtalk.subscription.service.PaymentGateway;
import com.peachfive.peachtalk.subscription.service.SubscriptionPeriods;
import com.peachfive.peachtalk.subscription.service.SubscriptionRenewalService;
import com.peachfive.peachtalk.subscription.service.SubscriptionRenewalService.Outcome;
import com.peachfive.peachtalk.subscription.service.TossPaymentGateway;
import com.peachfive.peachtalk.user.entity.Member;
import com.peachfive.peachtalk.user.repository.MemberRepository;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.temporal.ChronoUnit;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.client.RestClient;

/**
 * 자동 갱신을 실제 토스페이먼츠 테스트 서버로 확인하는 테스트 (S15P31C109-226 완료 기준: 토스 테스트 모드 확인).
 * SubscriptionRenewalTest와 같은 흐름을 가짜 연결부 대신 토스 테스트 키로 돌린다.
 * 키가 있을 때만 돈다. 없으면 건너뛰므로 CI·평소 ./mvnw test에는 영향이 없다.
 * 테스트 키라 실제 돈은 나가지 않는다. 승인될 때마다 토스 테스트 상점에 Pro 가격만큼 결제 기록이 남는다.
 *
 * 값은 TossPaymentGatewayLiveTest와 같다 (환경변수 먼저, 없으면 api/.env)
 * - TOSS_SECRET_KEY: API 개별 연동 테스트 시크릿 키 (test_sk_)
 * - TOSS_TEST_BILLING_KEY, TOSS_TEST_CUSTOMER_KEY: 미리 발급해 둔 테스트 빌링키와 발급할 때 쓴 customerKey
 */
@SpringBootTest
@Import(SubscriptionRenewalLiveTest.LiveGatewayConfig.class)
class SubscriptionRenewalLiveTest {

    private static final String BASE_URL = "https://api.tosspayments.com";
    private static final Map<String, String> DOT_ENV = readDotEnv(Path.of(".env"));
    private static final String SECRET_KEY = value("TOSS_SECRET_KEY");
    private static final String BILLING_KEY = value("TOSS_TEST_BILLING_KEY");
    private static final String CUSTOMER_KEY = value("TOSS_TEST_CUSTOMER_KEY");
    private static final String KEY_PATTERN = "[A-Za-z0-9_\\-=+/.]+";

    @Autowired private SubscriptionRenewalService renewalService;
    @Autowired private LiveGateway liveGateway;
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
                "TOSS_SECRET_KEY(test_sk_)가 없어 실제 토스 갱신 테스트를 건너뜁니다.");
        assumeTrue(BILLING_KEY != null && BILLING_KEY.matches(KEY_PATTERN)
                        && CUSTOMER_KEY != null && CUSTOMER_KEY.matches(KEY_PATTERN),
                "TOSS_TEST_BILLING_KEY·TOSS_TEST_CUSTOMER_KEY가 없어 실제 토스 갱신 테스트를 건너뜁니다.");
    }

    @BeforeEach
    void setUp() {
        // customer_key는 UNIQUE라, 로컬 DB에 같은 테스트 키를 쓰는 회원이 있으면 만들 수 없다
        Integer used = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM payment_customers WHERE customer_key = ?", Integer.class, CUSTOMER_KEY);
        assumeTrue(used != null && used == 0,
                "로컬 DB에 TOSS_TEST_CUSTOMER_KEY를 쓰는 회원이 이미 있어 건너뜁니다.");
        liveGateway.use(LiveGateway.Mode.NORMAL);
        memberId = givenMember();
    }

    @AfterEach
    void cleanUp() {
        liveGateway.use(LiveGateway.Mode.NORMAL);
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

    private Long givenMember() {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        Long id = memberRepository.saveAndFlush(new Member("renew-live-" + suffix + "@example.com",
                "not-used", "rl" + suffix, LocalDate.of(2001, 3, 14), null)).getId();
        subscriptionRepository.saveAndFlush(Subscription.free(id));
        return id;
    }

    // 테스트 빌링키를 카드로 등록하고, 기간이 어제 끝난 Pro 계약을 만든다
    private AutoRenewal givenDueContract() {
        paymentCustomerRepository.saveAndFlush(new PaymentCustomer(memberId, CUSTOMER_KEY));
        BillingKey card = billingKeyRepository.saveAndFlush(new BillingKey(memberId, BILLING_KEY, "테스트", "1234****"));
        OffsetDateTime end = OffsetDateTime.now().minusDays(1).truncatedTo(ChronoUnit.MICROS);
        OffsetDateTime start = end.minusMonths(1);
        Payment first = paymentRepository.saveAndFlush(new Payment(memberId,
                "ord_" + UUID.randomUUID().toString().replace("-", ""), TossPaymentGateway.PROVIDER_NAME, "PRO", proPrice()));
        subscriptionRepository.saveAndFlush(Subscription.paid(memberId, "PRO", first.getId(), start, end));
        return autoRenewalRepository.saveAndFlush(AutoRenewal.start(memberId, "PRO", card.getId(), start, end));
    }

    private int proPrice() {
        Integer price = jdbcTemplate.queryForObject("SELECT monthly_price FROM plans WHERE code = 'PRO'", Integer.class);
        return price == null ? 0 : price;
    }

    private AutoRenewal reload(AutoRenewal contract) {
        return autoRenewalRepository.findById(contract.getId()).orElseThrow();
    }

    private Payment onlyRenewalPayment(AutoRenewal contract) {
        List<Payment> payments = paymentRepository.findAll().stream()
                .filter(p -> contract.getId().equals(p.getAutoRenewalId()) && !p.isFirstPayment())
                .toList();
        assertThat(payments).hasSize(1);
        return payments.get(0);
    }

    // 승인 후: 우리 DB는 APPROVED·2회차·한 달 연장, 토스에도 같은 주문번호가 DONE·같은 금액으로 있다
    private void assertRenewedOnToss(AutoRenewal before) {
        Payment payment = onlyRenewalPayment(before);
        assertThat(payment.getStatus().name()).isEqualTo("APPROVED");
        assertThat(payment.getProvider()).isEqualTo(TossPaymentGateway.PROVIDER_NAME);
        assertThat(payment.getProviderPaymentKey()).isNotBlank();
        assertThat(payment.getAmount()).isEqualTo(proPrice());

        PaymentLookup onToss = liveGateway.normal().findPaymentByOrderId(payment.getOrderId()).orElseThrow();
        assertThat(onToss.isApproved()).isTrue();
        assertThat(onToss.amount()).isEqualTo(payment.getAmount());
        assertThat(onToss.providerPaymentKey()).isEqualTo(payment.getProviderPaymentKey());

        AutoRenewal after = reload(before);
        assertThat(after.getCurrentPeriodNo()).isEqualTo(2);
        assertThat(after.getCurrentPeriodEnd()).isEqualTo(SubscriptionPeriods.oneMonthAfter(before.getCurrentPeriodEnd()));
        assertThat(after.isLive()).isTrue();
    }

    // ===== 실제 토스 =====

    @Test
    void approved_extendsContract_andSecondRunDoesNotChargeAgain() {
        AutoRenewal contract = givenDueContract();

        assertThat(renewalService.process(contract.getId())).isEqualTo(Outcome.RENEWED);
        assertThat(renewalService.process(contract.getId())).isEqualTo(Outcome.SKIPPED);

        assertRenewedOnToss(contract);
    }

    @Test
    void declinedByTestCode_endsContractAsPaymentFailed() {
        AutoRenewal contract = givenDueContract();
        liveGateway.use(LiveGateway.Mode.DECLINE);

        assertThat(renewalService.process(contract.getId())).isEqualTo(Outcome.PAYMENT_FAILED);

        Payment payment = onlyRenewalPayment(contract);
        assertThat(payment.getStatus().name()).isEqualTo("FAILED");
        assertThat(payment.getFailureCode()).isEqualTo(LiveGateway.DECLINE_CODE);
        AutoRenewal after = reload(contract);
        assertThat(after.getStatus().name()).isEqualTo("ENDED");
        assertThat(after.getEndType().name()).isEqualTo("PAYMENT_FAILED");
        assertThat(after.getCurrentPeriodNo()).isEqualTo(1);
        // 재시도 없음, 카드는 남는다
        assertThat(renewalService.process(contract.getId())).isEqualTo(Outcome.SKIPPED);
        assertThat(billingKeyRepository.findById(contract.getBillingKeyId())).isPresent();
    }

    @Test
    void approvedButResponseLost_nextRunFindsItOnToss() {
        AutoRenewal contract = givenDueContract();
        liveGateway.use(LiveGateway.Mode.APPROVE_BUT_LOSE_RESPONSE);

        // 토스에서는 승인됐지만 응답을 못 받았다 → READY로 남는다
        assertThat(renewalService.process(contract.getId())).isEqualTo(Outcome.PENDING);
        assertThat(onlyRenewalPayment(contract).getStatus().name()).isEqualTo("READY");

        // 다음 실행: 토스 주문번호 조회로 승인을 확인하고 반영한다 (다시 결제하지 않는다)
        liveGateway.use(LiveGateway.Mode.NORMAL);
        assertThat(renewalService.process(contract.getId())).isEqualTo(Outcome.RENEWED);

        assertRenewedOnToss(contract);
    }

    // ===== 연결부 =====

    // 테스트마다 동작을 바꿀 수 있는 토스 연결부. 가짜 연결부 대신 갱신 서비스에 들어간다
    static class LiveGateway implements PaymentGateway {

        enum Mode { NORMAL, DECLINE, APPROVE_BUT_LOSE_RESPONSE }

        static final String DECLINE_CODE = "REJECT_CARD_PAYMENT";

        private TossPaymentGateway normal;
        private TossPaymentGateway declining;
        private Mode mode = Mode.NORMAL;

        // 키가 없으면 TossPaymentGateway가 만들어지지 않으므로, 키 확인(@BeforeAll)이 끝난 뒤 처음 쓸 때 만든다
        TossPaymentGateway normal() {
            if (normal == null) {
                normal = toss(RestClient.builder());
            }
            return normal;
        }

        private TossPaymentGateway declining() {
            if (declining == null) {
                // 토스 테스트 키 전용 헤더: 지정한 에러를 그대로 돌려준다 (라이브 키에서는 무시됨)
                declining = toss(RestClient.builder().defaultHeader("TossPayments-Test-Code", DECLINE_CODE));
            }
            return declining;
        }

        private static TossPaymentGateway toss(RestClient.Builder builder) {
            SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
            factory.setConnectTimeout(Duration.ofSeconds(3));
            factory.setReadTimeout(Duration.ofSeconds(60));
            return new TossPaymentGateway(builder.requestFactory(factory), BASE_URL, SECRET_KEY);
        }

        void use(Mode mode) {
            this.mode = mode;
        }

        @Override
        public String providerName() {
            return TossPaymentGateway.PROVIDER_NAME;
        }

        @Override
        public IssuedCard issueBillingKey(String customerKey, String authKey) {
            return normal().issueBillingKey(customerKey, authKey);
        }

        @Override
        public ApprovedPayment payWithBillingKey(BillingPaymentRequest request) {
            return switch (mode) {
                case NORMAL -> normal().payWithBillingKey(request);
                case DECLINE -> declining().payWithBillingKey(request);
                case APPROVE_BUT_LOSE_RESPONSE -> {
                    normal().payWithBillingKey(request);
                    throw new PaymentGatewayUnavailableException();
                }
            };
        }

        @Override
        public Optional<PaymentLookup> findPaymentByOrderId(String orderId) {
            return normal().findPaymentByOrderId(orderId);
        }

        @Override
        public void cancelPayment(String providerPaymentKey, String orderId, String reason) {
            normal().cancelPayment(providerPaymentKey, orderId, reason);
        }

        @Override
        public PartialCancelResult cancelPartially(PartialCancelRequest request) {
            return normal().cancelPartially(request);
        }

        @Override
        public void deleteBillingKey(String billingKey) {
            // 이 테스트에서는 공용 테스트 빌링키를 지우지 않는다
            throw new UnsupportedOperationException("live test does not delete the shared test billing key");
        }
    }

    @TestConfiguration
    static class LiveGatewayConfig {
        @Bean
        @Primary
        LiveGateway liveGateway() {
            return new LiveGateway();
        }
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
