package com.peachfive.peachtalk.user;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import com.peachfive.peachtalk.common.security.JwtProperties;
import com.peachfive.peachtalk.common.security.JwtProvider;
import com.peachfive.peachtalk.common.security.RefreshTokenClaims;
import com.peachfive.peachtalk.subscription.entity.Subscription;
import com.peachfive.peachtalk.subscription.repository.SubscriptionRepository;
import com.peachfive.peachtalk.user.entity.Member;
import com.peachfive.peachtalk.user.repository.MemberRepository;
import com.peachfive.peachtalk.user.service.RefreshTokenService;
import jakarta.persistence.EntityManager;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.time.LocalDate;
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
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.annotation.Transactional;

// 토큰 재발급 API(AUTH-3)를 실제 앱 설정·로컬 DB·Redis로 호출해 확인한다 (다중 기기 + Refresh 회전)
// @Transactional: 테스트마다 끝나면 DB는 롤백된다
// Redis에는 롤백이 적용되지 않으므로, 이 테스트에서 저장된 Refresh Token은 @AfterEach에서 지운다
@SpringBootTest
@AutoConfigureMockMvc
@Transactional
class AuthReissueTest {

    private static final String PASSWORD = "peach1234";
    private static final String INVALID_REFRESH_TOKEN = "INVALID_REFRESH_TOKEN";

    @Autowired private MockMvc mockMvc;
    @Autowired private MemberRepository memberRepository;
    @Autowired private SubscriptionRepository subscriptionRepository;
    @Autowired private PasswordEncoder passwordEncoder;
    @Autowired private JdbcTemplate jdbcTemplate;
    @Autowired private EntityManager entityManager;
    @Autowired private JwtProvider jwtProvider;
    @Autowired private JwtProperties jwtProperties;
    @Autowired private KeyPair jwtKeyPair;
    @Autowired private RefreshTokenService refreshTokenService;
    @Autowired private StringRedisTemplate redisTemplate;

    private Member member;

    // 기존 데이터와 겹치지 않는 테스트 회원 + Free 구독
    @BeforeEach
    void createMember() {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        member = memberRepository.saveAndFlush(new Member("reissue-" + suffix + "@example.com",
                passwordEncoder.encode(PASSWORD), "r" + suffix, LocalDate.of(2001, 3, 14), null));
        subscriptionRepository.saveAndFlush(Subscription.free(member.getId()));
    }

    @AfterEach
    void cleanUpRefreshTokens() {
        refreshTokenService.deleteAll(member.getId());
    }

    // ===== 도우미 =====

    // 로그인해서 받은 응답 본문 (기기 하나 로그인)
    private String login() throws Exception {
        return mockMvc.perform(post("/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"email": "%s", "password": "%s"}
                                """.formatted(member.getEmail(), PASSWORD)))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
    }

    private String loginAndGetRefreshToken() throws Exception {
        return JsonPath.read(login(), "$.tokens.refreshToken");
    }

    private ResultActions reissue(String refreshToken) throws Exception {
        return mockMvc.perform(post("/auth/reissue")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"refreshToken": "%s"}
                        """.formatted(refreshToken)));
    }

    private String reissueAndGetBody(String refreshToken) throws Exception {
        return reissue(refreshToken).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
    }

    // 응답의 Refresh Token에 해당하는 Redis 키가 있는지 (refresh:{memberId}:{tokenId})
    private boolean isStored(String refreshToken) {
        RefreshTokenClaims claims = jwtProvider.parseRefreshToken(refreshToken);
        return Boolean.TRUE.equals(
                redisTemplate.hasKey("refresh:" + claims.memberId() + ":" + claims.tokenId()));
    }

    private void expectInvalidRefreshToken(String refreshToken) throws Exception {
        reissue(refreshToken)
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value(INVALID_REFRESH_TOKEN))
                .andExpect(jsonPath("$.message").value("다시 로그인해 주세요."));
    }

    // Member에 상태 변경 메서드가 아직 없어(관리자·탈퇴 기능에서 추가) SQL로 바꾼다
    // clear(): JPA가 들고 있던 옛 상태(ACTIVE)를 버리고 DB 값을 다시 읽게 한다
    private void changeStatus(String sql) {
        entityManager.flush();
        jdbcTemplate.update(sql, member.getId());
        entityManager.clear();
    }

    // ===== 성공·회전 =====

    @Test
    void reissue_success_returnsNewTokens() throws Exception {
        String oldRefreshToken = loginAndGetRefreshToken();

        reissue(oldRefreshToken)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.accessToken").isNotEmpty())
                .andExpect(jsonPath("$.refreshToken").isNotEmpty())
                .andExpect(jsonPath("$.tokenType").value("Bearer"))
                .andExpect(jsonPath("$.accessTokenExpiresIn").value(1800))
                .andExpect(jsonPath("$.refreshTokenExpiresIn").value(1209600))
                .andExpect(jsonPath("$.member").doesNotExist());
    }

    @Test
    void reissue_rotatesRefreshToken_oldOneRemovedAndNewOneStored() throws Exception {
        String oldRefreshToken = loginAndGetRefreshToken();

        String newRefreshToken = JsonPath.read(reissueAndGetBody(oldRefreshToken), "$.refreshToken");

        assertThat(newRefreshToken).isNotEqualTo(oldRefreshToken);
        assertThat(isStored(oldRefreshToken)).isFalse();
        assertThat(isStored(newRefreshToken)).isTrue();
    }

    @Test
    void reissue_withAlreadyUsedRefreshToken_returns_401() throws Exception {
        // 회전 후에는 이전 Refresh Token을 다시 쓸 수 없다
        String oldRefreshToken = loginAndGetRefreshToken();
        reissueAndGetBody(oldRefreshToken);

        expectInvalidRefreshToken(oldRefreshToken);
    }

    @Test
    void reissue_canBeChained_withNewRefreshToken() throws Exception {
        // 앱은 매번 받은 새 Refresh Token으로 다음 재발급을 한다
        String first = loginAndGetRefreshToken();
        String second = JsonPath.read(reissueAndGetBody(first), "$.refreshToken");
        String third = JsonPath.read(reissueAndGetBody(second), "$.refreshToken");

        assertThat(isStored(third)).isTrue();
        assertThat(isStored(second)).isFalse();
    }

    @Test
    void reissuedAccessToken_passesAuthentication() throws Exception {
        String accessToken = JsonPath.read(reissueAndGetBody(loginAndGetRefreshToken()), "$.accessToken");

        // 아직 로그인이 필요한 실제 API가 없어 없는 주소로 확인한다 (인증 통과 → 404, 실패 → 401)
        mockMvc.perform(get("/no-such-path").header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken))
                .andExpect(status().isNotFound());
    }

    // ===== 다중 기기 =====

    @Test
    void reissue_onOneDevice_doesNotAffectOtherDevice() throws Exception {
        String phone = loginAndGetRefreshToken();
        String tablet = loginAndGetRefreshToken();

        reissueAndGetBody(phone);

        // 태블릿의 Refresh Token은 그대로 쓸 수 있다
        assertThat(isStored(tablet)).isTrue();
        reissue(tablet).andExpect(status().isOk());
    }

    // ===== 거절 (401 INVALID_REFRESH_TOKEN) =====

    @Test
    void reissue_withExpiredRefreshToken_returns_401() throws Exception {
        // 같은 키·발급자로, Refresh 유효기간만 음수로 준 발급기 = 이미 만료된 토큰
        JwtProvider expiredIssuer = new JwtProvider(new JwtProperties(jwtProperties.issuer(),
                jwtProperties.accessTokenExpiresIn(), -60, null, null), jwtKeyPair);

        expectInvalidRefreshToken(expiredIssuer.createRefreshToken(member.getId()).token());
    }

    @Test
    void reissue_withForgedRefreshToken_returns_401() throws Exception {
        // 다른 개인키로 서명한 토큰 = 위조
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        JwtProvider forger = new JwtProvider(jwtProperties, generator.generateKeyPair());

        expectInvalidRefreshToken(forger.createRefreshToken(member.getId()).token());
    }

    @Test
    void reissue_withAccessToken_returns_401() throws Exception {
        String accessToken = JsonPath.read(login(), "$.tokens.accessToken");

        expectInvalidRefreshToken(accessToken);
    }

    @Test
    void reissue_withMalformedToken_returns_401() throws Exception {
        expectInvalidRefreshToken("not-a-jwt");
    }

    @Test
    void reissue_withValidButUnstoredToken_returns_401() throws Exception {
        // 서명은 맞지만 Redis에 없는 토큰 (로그아웃·TTL 만료로 지워진 경우와 같다)
        String unstored = jwtProvider.createRefreshToken(member.getId()).token();

        expectInvalidRefreshToken(unstored);
    }

    @Test
    void reissue_forSuspendedMember_returns_401_andRevokesAllDevices() throws Exception {
        String phone = loginAndGetRefreshToken();
        String tablet = loginAndGetRefreshToken();
        changeStatus("UPDATE members SET status = 'SUSPENDED' WHERE id = ?");

        expectInvalidRefreshToken(phone);

        // 이용 제한 계정은 다른 기기의 Refresh Token도 함께 지운다
        assertThat(isStored(tablet)).isFalse();
    }

    @Test
    void reissue_forWithdrawnMember_returns_401() throws Exception {
        String refreshToken = loginAndGetRefreshToken();
        changeStatus("UPDATE members SET status = 'WITHDRAWN', withdrawn_at = now() WHERE id = ?");

        expectInvalidRefreshToken(refreshToken);
    }

    // ===== 입력값 검증 (400) =====

    @Test
    void reissue_withoutRefreshToken_returns_400() throws Exception {
        mockMvc.perform(post("/auth/reissue")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.message").value("필수값이 누락되었습니다."));
    }
}
