package com.peachfive.peachtalk.subscription;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.peachfive.peachtalk.common.config.ClockConfig;
import com.peachfive.peachtalk.common.security.JwtProvider;
import com.peachfive.peachtalk.subscription.entity.Payment;
import com.peachfive.peachtalk.subscription.entity.Subscription;
import com.peachfive.peachtalk.subscription.entity.UsageType;
import com.peachfive.peachtalk.subscription.repository.PaymentRepository;
import com.peachfive.peachtalk.subscription.repository.SubscriptionRepository;
import com.peachfive.peachtalk.subscription.service.UsageService;
import com.peachfive.peachtalk.user.entity.Member;
import com.peachfive.peachtalk.user.repository.MemberRepository;
import jakarta.persistence.EntityManager;
import java.time.LocalDate;
import java.time.OffsetDateTime;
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

// SUB-3 오늘 사용량 조회 GET /api/subscriptions/me/usage (S15P31C109-222)
// 응답 모양, 플랜별 한도, 남은 횟수 0 하한, 인증·이용 제한을 확인한다
// @Transactional: 테스트마다 끝나면 DB는 롤백된다
@SpringBootTest
@AutoConfigureMockMvc
@Transactional
class UsageApiTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private JwtProvider jwtProvider;
    @Autowired private MemberRepository memberRepository;
    @Autowired private PaymentRepository paymentRepository;
    @Autowired private SubscriptionRepository subscriptionRepository;
    @Autowired private UsageService usageService;
    @Autowired private JdbcTemplate jdbcTemplate;
    @Autowired private EntityManager entityManager;

    private Member member;

    @BeforeEach
    void setUp() {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        member = memberRepository.saveAndFlush(new Member("usageapi-" + suffix + "@example.com", "hashed",
                "a" + suffix, LocalDate.of(2001, 3, 14), null));
    }

    private ResultActions getUsage() throws Exception {
        String token = jwtProvider.createAccessToken(member.getId(), member.getRole().name());
        return mockMvc.perform(get("/subscriptions/me/usage").header(HttpHeaders.AUTHORIZATION, "Bearer " + token));
    }

    @Test
    void free_returnsTodayUsage_withResetAtNextMidnightKst() throws Exception {
        usageService.charge(member.getId(), UsageType.CHAT, "a");
        usageService.charge(member.getId(), UsageType.CHAT, "b");
        LocalDate today = LocalDate.now(ClockConfig.KST);

        getUsage()
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.planCode").value("FREE"))
                .andExpect(jsonPath("$.usageDate").value(today.toString()))
                .andExpect(jsonPath("$.resetsAt").value(today.plusDays(1) + "T00:00:00+09:00"))
                .andExpect(jsonPath("$.usages.length()").value(1))
                .andExpect(jsonPath("$.usages[0].usageType").value("CHAT"))
                .andExpect(jsonPath("$.usages[0].limit").value(20))
                .andExpect(jsonPath("$.usages[0].used").value(2))
                .andExpect(jsonPath("$.usages[0].remaining").value(18));
    }

    // 오늘 아직 쓰지 않았으면 used 0
    @Test
    void noUsageYet_isZeroUsed() throws Exception {
        getUsage()
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.usages[0].used").value(0))
                .andExpect(jsonPath("$.usages[0].remaining").value(20));
    }

    // 한도가 없는 종류(FREE의 TTS·선제발화, plan_limits에 행 없음)는 목록에 나오지 않는다
    @Test
    void typesWithoutLimitRow_areNotListed() throws Exception {
        getUsage()
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.usages[?(@.usageType == 'TTS')]").isEmpty())
                .andExpect(jsonPath("$.usages[?(@.usageType == 'PROACTIVE')]").isEmpty());
    }

    @Test
    void paidPlan_showsItsPlanAndLimit() throws Exception {
        OffsetDateTime now = OffsetDateTime.now(ClockConfig.KST);
        Payment payment = paymentRepository.saveAndFlush(
                new Payment(member.getId(), "order-" + UUID.randomUUID(), "TOSS", "PRO", 4900));
        subscriptionRepository.saveAndFlush(Subscription.paid(member.getId(), "PRO", payment.getId(),
                now.minusDays(1), now.plusDays(29)));

        getUsage()
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.planCode").value("PRO"))
                .andExpect(jsonPath("$.usages[0].limit").value(100))
                .andExpect(jsonPath("$.usages[0].remaining").value(100));
    }

    // 플랜이 내려간 날: 이미 쓴 횟수가 새 한도보다 많아도 remaining은 0 (음수 아님), used는 그대로
    @Test
    void usedOverLimit_remainingIsZero() throws Exception {
        jdbcTemplate.update("INSERT INTO daily_usages (member_id, usage_date, usage_type, used_count) "
                + "VALUES (?, ?, 'CHAT', 30)", member.getId(), LocalDate.now(ClockConfig.KST));

        getUsage()
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.usages[0].used").value(30))
                .andExpect(jsonPath("$.usages[0].remaining").value(0));
    }

    @Test
    void withoutToken_is401() throws Exception {
        mockMvc.perform(get("/subscriptions/me/usage"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void suspendedMember_is403() throws Exception {
        jdbcTemplate.update("UPDATE members SET status = 'SUSPENDED' WHERE id = ?", member.getId());
        entityManager.clear();

        getUsage()
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("MEMBER_SUSPENDED"));
    }
}
