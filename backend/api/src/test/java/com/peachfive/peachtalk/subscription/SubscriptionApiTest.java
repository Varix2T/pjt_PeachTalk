package com.peachfive.peachtalk.subscription;

import static org.hamcrest.Matchers.endsWith;
import static org.hamcrest.Matchers.nullValue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.peachfive.peachtalk.common.security.JwtProvider;
import com.peachfive.peachtalk.subscription.entity.AutoRenewal;
import com.peachfive.peachtalk.subscription.entity.BillingKey;
import com.peachfive.peachtalk.subscription.entity.Payment;
import com.peachfive.peachtalk.subscription.entity.Subscription;
import com.peachfive.peachtalk.subscription.repository.AutoRenewalRepository;
import com.peachfive.peachtalk.subscription.repository.BillingKeyRepository;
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

// 플랜 목록(SUB-1)·내 구독 조회(SUB-2)를 실제 주소로 호출해 응답 모양과 401·403을 확인한다
// Access Token은 로그인 없이 JwtProvider로 직접 만든다 → Redis에 남는 것이 없다
// @Transactional: 테스트마다 끝나면 DB는 롤백된다
@SpringBootTest
@AutoConfigureMockMvc
@Transactional
class SubscriptionApiTest {

    private static final OffsetDateTime NOW = OffsetDateTime.now(ZoneOffset.UTC).truncatedTo(ChronoUnit.MICROS);

    @Autowired private MockMvc mockMvc;
    @Autowired private JwtProvider jwtProvider;
    @Autowired private MemberRepository memberRepository;
    @Autowired private SubscriptionRepository subscriptionRepository;
    @Autowired private PaymentRepository paymentRepository;
    @Autowired private BillingKeyRepository billingKeyRepository;
    @Autowired private AutoRenewalRepository autoRenewalRepository;
    @Autowired private JdbcTemplate jdbcTemplate;
    @Autowired private EntityManager entityManager;

    private Member member;

    @BeforeEach
    void createMember() {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        member = memberRepository.saveAndFlush(new Member("subapi-" + suffix + "@example.com", "hashed",
                "p" + suffix, LocalDate.of(2001, 3, 14), null));
        subscriptionRepository.saveAndFlush(Subscription.free(member.getId()));
    }

    private String token() {
        return jwtProvider.createAccessToken(member.getId(), member.getRole().name());
    }

    private ResultActions call(String path, String accessToken) throws Exception {
        return mockMvc.perform(get(path).header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken));
    }

    // 회원 상태를 DB에서 직접 바꾼다. JPA가 기억해 둔 옛 상태를 비워야 새 상태를 읽는다
    private void changeStatus(String sql) {
        jdbcTemplate.update(sql, member.getId());
        entityManager.clear();
    }

    // 유료 이용 중 (PRO, 자동 갱신 ACTIVE, 신한 카드)
    private BillingKey subscribePro(OffsetDateTime start, OffsetDateTime end) {
        Payment payment = paymentRepository.saveAndFlush(new Payment(member.getId(),
                "ord_" + UUID.randomUUID().toString().replace("-", ""), "FAKE", "PRO", 4900));
        subscriptionRepository.saveAndFlush(Subscription.paid(member.getId(), "PRO", payment.getId(), start, end));
        BillingKey card = billingKeyRepository.saveAndFlush(new BillingKey(member.getId(),
                "test-billing-key-" + UUID.randomUUID(), "신한", "53651011****333*"));
        autoRenewalRepository.saveAndFlush(AutoRenewal.start(member.getId(), "PRO", card.getId(), start, end));
        entityManager.clear();
        return card;
    }

    // ── SUB-1 GET /api/plans ──────────────────────────

    @Test
    void plans_returnsPlansWithLimits() throws Exception {
        call("/plans", token())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.plans[0].planCode").value("FREE"))
                .andExpect(jsonPath("$.plans[0].name").value("Free"))
                .andExpect(jsonPath("$.plans[0].monthlyPrice").value(0))
                .andExpect(jsonPath("$.plans[0].limits.chatDaily").value(20))
                .andExpect(jsonPath("$.plans[?(@.planCode == 'PRO')].monthlyPrice").value(4900));
    }

    @Test
    void plans_withoutToken_is401() throws Exception {
        mockMvc.perform(get("/plans"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("UNAUTHORIZED"));
    }

    @Test
    void plans_suspendedMember_canStillSeeList() throws Exception {
        changeStatus("UPDATE members SET status = 'SUSPENDED' WHERE id = ?");

        call("/plans", token()).andExpect(status().isOk());
    }

    // ── SUB-2 GET /api/subscriptions/me ───────────────

    @Test
    void me_freeMember() throws Exception {
        call("/subscriptions/me", token())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.planCode").value("FREE"))
                .andExpect(jsonPath("$.status").value(nullValue()))
                .andExpect(jsonPath("$.startedAt").value(nullValue()))
                .andExpect(jsonPath("$.expiresAt").value(nullValue()))
                .andExpect(jsonPath("$.autoRenew").value(false))
                .andExpect(jsonPath("$.nextBillingAt").value(nullValue()))
                .andExpect(jsonPath("$.card").value(nullValue()))
                .andExpect(jsonPath("$.renewalPending").value(false));
    }

    // 갱신 대기 (S15P31C109-299): 기간이 끝났지만 갱신 전이면 유료 플랜 유지 + renewalPending
    @Test
    void me_renewalPending_keepsPaidPlan() throws Exception {
        OffsetDateTime end = NOW.minusMinutes(5);
        subscribePro(end.minusMonths(1), end);

        call("/subscriptions/me", token())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.planCode").value("PRO"))
                .andExpect(jsonPath("$.status").value("ACTIVE"))
                .andExpect(jsonPath("$.renewalPending").value(true))
                .andExpect(jsonPath("$.expiresAt").value(endsWith("+09:00")));
    }

    @Test
    void me_activeSubscription_inKoreanTime() throws Exception {
        OffsetDateTime start = NOW.minusDays(3);
        BillingKey card = subscribePro(start, start.plusMonths(1));

        call("/subscriptions/me", token())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.planCode").value("PRO"))
                .andExpect(jsonPath("$.status").value("ACTIVE"))
                .andExpect(jsonPath("$.autoRenew").value(true))
                .andExpect(jsonPath("$.startedAt").value(endsWith("+09:00")))
                .andExpect(jsonPath("$.expiresAt").value(endsWith("+09:00")))
                .andExpect(jsonPath("$.nextBillingAt").value(endsWith("+09:00")))
                .andExpect(jsonPath("$.card.cardId").value(card.getId()))
                .andExpect(jsonPath("$.card.company").value("신한"))
                .andExpect(jsonPath("$.card.maskedNumber").value("53651011****333*"));
    }

    @Test
    void me_withoutToken_is401() throws Exception {
        mockMvc.perform(get("/subscriptions/me"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("UNAUTHORIZED"));
    }

    @Test
    void me_suspendedMember_is403() throws Exception {
        changeStatus("UPDATE members SET status = 'SUSPENDED' WHERE id = ?");

        call("/subscriptions/me", token())
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("MEMBER_SUSPENDED"));
    }

    @Test
    void me_withdrawnMember_is401() throws Exception {
        changeStatus("UPDATE members SET status = 'WITHDRAWN', withdrawn_at = now() WHERE id = ?");

        call("/subscriptions/me", token())
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("UNAUTHORIZED"));
    }
}
