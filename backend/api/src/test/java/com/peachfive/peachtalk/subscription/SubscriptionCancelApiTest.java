package com.peachfive.peachtalk.subscription;

import static org.hamcrest.Matchers.nullValue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.peachfive.peachtalk.common.security.JwtProvider;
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
import com.peachfive.peachtalk.user.entity.Member;
import com.peachfive.peachtalk.user.repository.MemberRepository;
import jakarta.persistence.EntityManager;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpHeaders;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.annotation.Transactional;

// 구독 해지(SUB-5)를 실제 주소로 호출해 응답 모양·오류 코드를 확인한다
// Access Token은 JwtProvider로 직접 만든다. @Transactional: 테스트마다 끝나면 DB는 롤백된다
@SpringBootTest
@AutoConfigureMockMvc
@Transactional
class SubscriptionCancelApiTest {

    private static final OffsetDateTime NOW = OffsetDateTime.now(ZoneOffset.UTC).truncatedTo(ChronoUnit.MICROS);

    @Autowired private MockMvc mockMvc;
    @Autowired private JwtProvider jwtProvider;
    @Autowired private MemberRepository memberRepository;
    @Autowired private PaymentCustomerRepository paymentCustomerRepository;
    @Autowired private SubscriptionRepository subscriptionRepository;
    @Autowired private PaymentRepository paymentRepository;
    @Autowired private BillingKeyRepository billingKeyRepository;
    @Autowired private AutoRenewalRepository autoRenewalRepository;
    @Autowired private JdbcTemplate jdbcTemplate;
    @Autowired private EntityManager entityManager;

    private Member member;

    @BeforeEach
    void setUp() {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        member = memberRepository.saveAndFlush(new Member("cancelapi-" + suffix + "@example.com", "hashed",
                "a" + suffix, LocalDate.of(2001, 3, 14), null));
        subscriptionRepository.saveAndFlush(Subscription.free(member.getId()));
        paymentCustomerRepository.saveAndFlush(PaymentCustomer.issue(member.getId()));
    }

    private void subscribePro() {
        OffsetDateTime start = NOW.minusDays(3);
        OffsetDateTime end = start.plusMonths(1);
        Payment payment = paymentRepository.saveAndFlush(new Payment(member.getId(),
                "ord_" + UUID.randomUUID().toString().replace("-", ""), "FAKE", "PRO", 4900));
        subscriptionRepository.saveAndFlush(Subscription.paid(member.getId(), "PRO", payment.getId(), start, end));
        BillingKey card = billingKeyRepository.saveAndFlush(new BillingKey(member.getId(),
                "test-billing-key-" + UUID.randomUUID(), "신한", "53651011****333*"));
        autoRenewalRepository.saveAndFlush(AutoRenewal.start(member.getId(), "PRO", card.getId(), start, end));
        entityManager.clear();
    }

    private String token() {
        return jwtProvider.createAccessToken(member.getId(), member.getRole().name());
    }

    private ResultActions cancel() throws Exception {
        return mockMvc.perform(post("/subscriptions/me/cancel").header(HttpHeaders.AUTHORIZATION, "Bearer " + token()));
    }

    @Test
    void cancel_returnsCancelScheduledSubscription() throws Exception {
        subscribePro();

        cancel()
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.planCode").value("PRO"))
                .andExpect(jsonPath("$.status").value("CANCEL_SCHEDULED"))
                .andExpect(jsonPath("$.autoRenew").value(false))
                .andExpect(jsonPath("$.nextBillingAt").value(nullValue()))
                .andExpect(jsonPath("$.expiresAt").isNotEmpty())
                .andExpect(jsonPath("$.card.company").value("신한"));

        // 내 구독 조회도 같은 상태
        mockMvc.perform(get("/subscriptions/me").header(HttpHeaders.AUTHORIZATION, "Bearer " + token()))
                .andExpect(jsonPath("$.status").value("CANCEL_SCHEDULED"))
                .andExpect(jsonPath("$.planCode").value("PRO"));
    }

    @Test
    void cancel_twice_is409AlreadyCanceled() throws Exception {
        subscribePro();
        cancel().andExpect(status().isOk());

        cancel()
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("ALREADY_CANCELED"))
                .andExpect(jsonPath("$.message").value("이미 해지 예약된 구독입니다."));
    }

    @Test
    void cancel_withoutContract_is409NoPaidSubscription() throws Exception {
        cancel()
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("NO_PAID_SUBSCRIPTION"))
                .andExpect(jsonPath("$.message").value("이용 중인 유료 구독이 없습니다."));
    }

    @Test
    void cancel_withoutToken_is401() throws Exception {
        mockMvc.perform(post("/subscriptions/me/cancel"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("UNAUTHORIZED"));
    }

    @Test
    void cancel_suspendedMember_is403() throws Exception {
        subscribePro();
        jdbcTemplate.update("UPDATE members SET status = 'SUSPENDED' WHERE id = ?", member.getId());
        entityManager.clear();

        cancel()
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("MEMBER_SUSPENDED"));
    }
}
