package com.peachfive.peachtalk.user;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import com.peachfive.peachtalk.common.security.JwtProvider;
import com.peachfive.peachtalk.subscription.entity.Payment;
import com.peachfive.peachtalk.subscription.entity.Subscription;
import com.peachfive.peachtalk.subscription.repository.PaymentRepository;
import com.peachfive.peachtalk.subscription.repository.SubscriptionRepository;
import com.peachfive.peachtalk.user.entity.Member;
import com.peachfive.peachtalk.user.entity.MemberStatus;
import com.peachfive.peachtalk.user.repository.MemberRepository;
import com.peachfive.peachtalk.user.service.RefreshTokenService;
import jakarta.persistence.EntityManager;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.transaction.TestTransaction;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.annotation.Transactional;

// 회원 탈퇴 API(AUTH-7, POST /api/members/me/withdrawal)를 실제 앱 설정·로컬 DB·Redis로 호출해 확인한다
// 검사 순서·커밋 후 정리(이미지·토큰·AI 알림)의 세부는 MemberWithdrawServiceTest에서 확인한다. 여기서는 응답 형식을 본다
// @Transactional: 기본은 롤백. "탈퇴 후 다른 API가 막히는지"는 직접 커밋한 뒤 확인하고 @AfterEach에서 지운다
@SpringBootTest
@AutoConfigureMockMvc
@Transactional
class MemberWithdrawTest {

    private static final String PASSWORD = "peach1234";

    @Autowired private MockMvc mockMvc;
    @Autowired private MemberRepository memberRepository;
    @Autowired private SubscriptionRepository subscriptionRepository;
    @Autowired private PaymentRepository paymentRepository;
    @Autowired private PasswordEncoder passwordEncoder;
    @Autowired private JwtProvider jwtProvider;
    @Autowired private RefreshTokenService refreshTokenService;
    @Autowired private JdbcTemplate jdbcTemplate;
    @Autowired private EntityManager entityManager;

    private Member member;
    private String accessToken;
    private boolean committed;

    @BeforeEach
    void createMember() {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        member = memberRepository.saveAndFlush(new Member("withdraw-api-" + suffix + "@example.com",
                passwordEncoder.encode(PASSWORD), "a" + suffix, LocalDate.of(2001, 3, 14), null));
        subscriptionRepository.saveAndFlush(Subscription.free(member.getId()));
        accessToken = jwtProvider.createAccessToken(member.getId(), member.getRole().name());
    }

    // 직접 커밋한 테스트는 롤백되지 않으므로 만든 데이터를 지운다 (FK 순서: 구독 → 결제 → 회원)
    @AfterEach
    void cleanUp() {
        refreshTokenService.deleteAll(member.getId());
        if (committed) {
            jdbcTemplate.update("DELETE FROM subscriptions WHERE member_id = ?", member.getId());
            jdbcTemplate.update("DELETE FROM payments WHERE member_id = ?", member.getId());
            jdbcTemplate.update("DELETE FROM members WHERE id = ?", member.getId());
        }
    }

    // ===== 도우미 =====

    private ResultActions withdraw(String token, String json) throws Exception {
        return mockMvc.perform(post("/members/me/withdrawal")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON)
                .content(json));
    }

    private ResultActions withdraw(String json) throws Exception {
        return withdraw(accessToken, json);
    }

    private static String body(String password) {
        return """
                {"password": "%s", "reason": "서비스를 잘 쓰지 않아요"}
                """.formatted(password);
    }

    private ResultActions login() throws Exception {
        return mockMvc.perform(post("/auth/login")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"email": "%s", "password": "%s"}
                        """.formatted(member.getEmail(), PASSWORD)));
    }

    private Member reload() {
        entityManager.clear();
        return memberRepository.findById(member.getId()).orElseThrow();
    }

    private void changeStatus(String sql) {
        jdbcTemplate.update(sql, member.getId());
        entityManager.clear();
    }

    private void givenPaidSubscription() {
        OffsetDateTime now = OffsetDateTime.now();
        Payment payment = paymentRepository.saveAndFlush(
                new Payment(member.getId(), "order-" + UUID.randomUUID(), "TOSS", "PRO", 4900));
        subscriptionRepository.saveAndFlush(Subscription.paid(member.getId(), "PRO",
                payment.getId(), now.minusDays(1), now.plusDays(29)));
    }

    private void commit() {
        committed = true;
        TestTransaction.flagForCommit();
        TestTransaction.end();
    }

    // ===== 성공 (204) =====

    @Test
    void withdraw_returns_204_withoutBody() throws Exception {
        withdraw(body(PASSWORD))
                .andExpect(status().isNoContent())
                .andExpect(content().string(""));

        Member withdrawn = reload();
        assertThat(withdrawn.getStatus()).isEqualTo(MemberStatus.WITHDRAWN);
        assertThat(withdrawn.getWithdrawalReason()).isEqualTo("서비스를 잘 쓰지 않아요");
    }

    @Test
    void withdraw_withPasswordOnly_returns_204() throws Exception {
        withdraw("""
                {"password": "%s"}
                """.formatted(PASSWORD))
                .andExpect(status().isNoContent());

        assertThat(reload().getWithdrawalReason()).isNull();
    }

    @Test
    void suspendedMember_withdraw_returns_204() throws Exception {
        changeStatus("UPDATE members SET status = 'SUSPENDED' WHERE id = ?");

        withdraw(body(PASSWORD)).andExpect(status().isNoContent());
    }

    @Test
    void paidMember_withConfirm_returns_204() throws Exception {
        givenPaidSubscription();

        withdraw("""
                {"password": "%s", "confirmActiveSubscription": true}
                """.formatted(PASSWORD))
                .andExpect(status().isNoContent());
    }

    // ===== 입력 오류 (400) =====

    @Test
    void wrongPassword_returns_400_passwordMismatch() throws Exception {
        withdraw(body("wrong-password"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("PASSWORD_MISMATCH"))
                .andExpect(jsonPath("$.message").value("비밀번호가 일치하지 않습니다."));

        assertThat(reload().getStatus()).isEqualTo(MemberStatus.ACTIVE);
    }

    @Test
    void missingPassword_returns_400_validationFailed() throws Exception {
        withdraw("""
                {"reason": "그냥요"}
                """)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.message").value("비밀번호를 입력해 주세요."));
    }

    @Test
    void reasonOver200Chars_returns_400_validationFailed() throws Exception {
        withdraw("""
                {"password": "%s", "reason": "%s"}
                """.formatted(PASSWORD, "가".repeat(201)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.message").value("탈퇴 사유는 200자 이하로 입력해 주세요."));
    }

    @Test
    void emptyBody_returns_400_invalidRequest() throws Exception {
        withdraw("")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
    }

    // ===== 유료 구독 확인 (409) =====

    @Test
    void paidMember_withoutConfirm_returns_409() throws Exception {
        givenPaidSubscription();

        withdraw(body(PASSWORD))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("ACTIVE_SUBSCRIPTION_NOT_CONFIRMED"))
                .andExpect(jsonPath("$.message").value("유료 구독 중입니다. 탈퇴 전 구독 상태를 확인해 주세요."));

        assertThat(reload().getStatus()).isEqualTo(MemberStatus.ACTIVE);
    }

    // ===== 인증 실패 (401) =====

    @Test
    void withoutToken_returns_401() throws Exception {
        mockMvc.perform(post("/members/me/withdrawal")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body(PASSWORD)))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("UNAUTHORIZED"));
    }

    @Test
    void alreadyWithdrawn_returns_401() throws Exception {
        changeStatus("UPDATE members SET status = 'WITHDRAWN', withdrawn_at = now() WHERE id = ?");

        withdraw(body(PASSWORD))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("UNAUTHORIZED"));
    }

    // ===== 탈퇴 후 =====

    @Test
    void afterWithdrawal_loginReissueGetMeAndWithdrawAreBlocked() throws Exception {
        // 탈퇴 전에 로그인해 둔 기기의 토큰 (Refresh Token은 Redis에 저장된다)
        String loginBody = login().andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        String oldAccessToken = JsonPath.read(loginBody, "$.tokens.accessToken");
        String oldRefreshToken = JsonPath.read(loginBody, "$.tokens.refreshToken");

        withdraw(oldAccessToken, body(PASSWORD)).andExpect(status().isNoContent());
        commit();

        // 같은 이메일·비밀번호로 로그인할 수 없다
        login().andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("INVALID_CREDENTIALS"));
        // 탈퇴 전 Refresh Token으로 재발급할 수 없다
        mockMvc.perform(post("/auth/reissue")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"refreshToken": "%s"}
                                """.formatted(oldRefreshToken)))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("INVALID_REFRESH_TOKEN"));
        // 만료 전 Access Token으로도 내 정보 조회·다시 탈퇴를 할 수 없다
        mockMvc.perform(get("/members/me").header(HttpHeaders.AUTHORIZATION, "Bearer " + oldAccessToken))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("UNAUTHORIZED"));
        withdraw(oldAccessToken, body(PASSWORD))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("UNAUTHORIZED"));
    }
}
