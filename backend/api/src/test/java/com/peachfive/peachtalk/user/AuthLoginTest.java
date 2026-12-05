package com.peachfive.peachtalk.user;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import static org.assertj.core.api.Assertions.assertThat;

import com.jayway.jsonpath.JsonPath;
import com.peachfive.peachtalk.common.security.JwtProvider;
import com.peachfive.peachtalk.common.security.RefreshTokenClaims;
import com.peachfive.peachtalk.subscription.entity.Payment;
import com.peachfive.peachtalk.subscription.entity.Subscription;
import com.peachfive.peachtalk.subscription.repository.PaymentRepository;
import com.peachfive.peachtalk.subscription.repository.SubscriptionRepository;
import com.peachfive.peachtalk.user.entity.Member;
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
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

// 로그인 API(AUTH-2)를 실제 앱 설정·로컬 DB·Redis로 호출해 확인한다
// @Transactional: 테스트마다 끝나면 롤백하므로 DB에 데이터가 남지 않는다
// Redis에는 롤백이 적용되지 않으므로, 로그인으로 저장된 Refresh Token은 @AfterEach에서 지운다
@SpringBootTest
@AutoConfigureMockMvc
@Transactional
class AuthLoginTest {

    private static final String PASSWORD = "peach1234";

    @Autowired private MockMvc mockMvc;
    @Autowired private MemberRepository memberRepository;
    @Autowired private SubscriptionRepository subscriptionRepository;
    @Autowired private PaymentRepository paymentRepository;
    @Autowired private PasswordEncoder passwordEncoder;
    @Autowired private JdbcTemplate jdbcTemplate;
    @Autowired private EntityManager entityManager;
    @Autowired private JwtProvider jwtProvider;
    @Autowired private RefreshTokenService refreshTokenService;
    @Autowired private StringRedisTemplate redisTemplate;

    private Member member;

    @AfterEach
    void cleanUpRefreshTokens() {
        refreshTokenService.deleteAll(member.getId());
    }

    // 응답의 Refresh Token에 해당하는 Redis 키가 있는지 (refresh:{memberId}:{tokenId})
    private boolean isStored(String refreshToken) {
        RefreshTokenClaims claims = jwtProvider.parseRefreshToken(refreshToken);
        return Boolean.TRUE.equals(
                redisTemplate.hasKey("refresh:" + claims.memberId() + ":" + claims.tokenId()));
    }

    private String loginAndGetRefreshToken() throws Exception {
        String body = mockMvc.perform(post("/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(loginBody(member.getEmail(), PASSWORD)))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        return JsonPath.read(body, "$.tokens.refreshToken");
    }

    // 기존 데이터와 겹치지 않는 테스트 회원 + Free 구독
    @BeforeEach
    void createMember() {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        member = memberRepository.saveAndFlush(new Member("login-" + suffix + "@example.com",
                passwordEncoder.encode(PASSWORD), "l" + suffix, LocalDate.of(2001, 3, 14), null));
        subscriptionRepository.saveAndFlush(Subscription.free(member.getId()));
    }

    private static String loginBody(String email, String password) {
        return """
                {"email": "%s", "password": "%s"}
                """.formatted(email, password);
    }

    private String loginAndGetAccessToken() throws Exception {
        String body = mockMvc.perform(post("/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(loginBody(member.getEmail(), PASSWORD)))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        return JsonPath.read(body, "$.tokens.accessToken");
    }

    // Member에 상태 변경 메서드가 아직 없어(관리자·탈퇴 기능에서 추가) SQL로 바꾼다
    // clear(): JPA가 들고 있던 옛 상태(ACTIVE)를 버리고 DB 값을 다시 읽게 한다
    private void changeStatus(String sql) {
        entityManager.flush();
        jdbcTemplate.update(sql, member.getId());
        entityManager.clear();
    }

    @Test
    void login_withCorrectPassword_returnsMemberAndTokens() throws Exception {
        mockMvc.perform(post("/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(loginBody(member.getEmail(), PASSWORD)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.member.memberId").value(member.getId()))
                .andExpect(jsonPath("$.member.nickname").value(member.getNickname()))
                .andExpect(jsonPath("$.member.role").value("MEMBER"))
                .andExpect(jsonPath("$.member.planCode").value("FREE"))
                .andExpect(jsonPath("$.tokens.accessToken").isNotEmpty())
                .andExpect(jsonPath("$.tokens.refreshToken").isNotEmpty())
                .andExpect(jsonPath("$.tokens.tokenType").value("Bearer"))
                .andExpect(jsonPath("$.tokens.accessTokenExpiresIn").value(1800))
                .andExpect(jsonPath("$.tokens.refreshTokenExpiresIn").value(1209600));
    }

    @Test
    void login_storesRefreshTokenInRedis() throws Exception {
        String refreshToken = loginAndGetRefreshToken();

        assertThat(isStored(refreshToken)).isTrue();
    }

    @Test
    void login_onTwoDevices_storesTwoRefreshTokens() throws Exception {
        // 다중 기기: 두 번 로그인하면 기기마다 다른 Refresh Token이 따로 저장되고, 앞의 것도 유지된다
        String phone = loginAndGetRefreshToken();
        String tablet = loginAndGetRefreshToken();

        assertThat(phone).isNotEqualTo(tablet);
        assertThat(isStored(phone)).isTrue();
        assertThat(isStored(tablet)).isTrue();
    }

    @Test
    void failedLogin_storesNoRefreshToken() throws Exception {
        mockMvc.perform(post("/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(loginBody(member.getEmail(), "wrong-password1")))
                .andExpect(status().isUnauthorized());

        // 테스트에서는 키가 적어 KEYS로 확인한다 (운영 코드는 SCAN 사용)
        assertThat(redisTemplate.keys("refresh:" + member.getId() + ":*")).isEmpty();
    }

    @Test
    void login_isCaseInsensitive_forEmail() throws Exception {
        mockMvc.perform(post("/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(loginBody(member.getEmail().toUpperCase(), PASSWORD)))
                .andExpect(status().isOk());
    }

    @Test
    void login_withActivePaidPlan_returnsThatPlanCode() throws Exception {
        OffsetDateTime now = OffsetDateTime.now();
        Payment payment = paymentRepository.saveAndFlush(
                new Payment(member.getId(), "order-" + UUID.randomUUID(), "TOSS", "PRO", 4900));
        subscriptionRepository.saveAndFlush(Subscription.paid(member.getId(), "PRO",
                payment.getId(), now.minusDays(1), now.plusDays(29)));

        mockMvc.perform(post("/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(loginBody(member.getEmail(), PASSWORD)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.member.planCode").value("PRO"));
    }

    @Test
    void login_withWrongPassword_returns_401_invalidCredentials() throws Exception {
        mockMvc.perform(post("/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(loginBody(member.getEmail(), "wrong-password1")))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("INVALID_CREDENTIALS"));
    }

    @Test
    void login_withUnknownEmail_returns_401_invalidCredentials() throws Exception {
        // 계정이 있는지 드러나지 않도록 비밀번호가 틀릴 때와 같은 응답
        mockMvc.perform(post("/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(loginBody("nobody-" + UUID.randomUUID() + "@example.com", PASSWORD)))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("INVALID_CREDENTIALS"));
    }

    @Test
    void login_withdrawnMember_returns_401_invalidCredentials() throws Exception {
        changeStatus("UPDATE members SET status = 'WITHDRAWN', withdrawn_at = now() WHERE id = ?");

        mockMvc.perform(post("/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(loginBody(member.getEmail(), PASSWORD)))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("INVALID_CREDENTIALS"));
    }

    @Test
    void login_suspendedMember_returns_403_memberSuspended() throws Exception {
        changeStatus("UPDATE members SET status = 'SUSPENDED' WHERE id = ?");

        mockMvc.perform(post("/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(loginBody(member.getEmail(), PASSWORD)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("MEMBER_SUSPENDED"));
    }

    @Test
    void login_suspendedMember_withWrongPassword_returns_401() throws Exception {
        // 비밀번호가 틀리면 정지 여부를 알려 주지 않는다
        changeStatus("UPDATE members SET status = 'SUSPENDED' WHERE id = ?");

        mockMvc.perform(post("/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(loginBody(member.getEmail(), "wrong-password1")))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("INVALID_CREDENTIALS"));
    }

    @Test
    void login_withInvalidEmailFormat_returns_400_validationFailed() throws Exception {
        mockMvc.perform(post("/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(loginBody("not-an-email", PASSWORD)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.message").value("이메일 형식이 올바르지 않습니다."));
    }

    @Test
    void issuedAccessToken_passesAuthentication() throws Exception {
        String accessToken = loginAndGetAccessToken();

        // 아직 로그인이 필요한 실제 API가 없어서 없는 주소로 확인한다
        // 토큰이 있으면 인증을 통과해 404, 없으면 인증에서 막혀 401
        mockMvc.perform(get("/no-such-path").header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken))
                .andExpect(status().isNotFound());
        mockMvc.perform(get("/no-such-path"))
                .andExpect(status().isUnauthorized());
    }
}
