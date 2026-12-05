package com.peachfive.peachtalk.user;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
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
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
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
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.annotation.Transactional;

// 로그아웃 API(AUTH-4)를 실제 앱 설정·로컬 DB·Redis로 호출해 확인한다
// 이 기기의 Refresh Token만 지우고 204. 잘못됐거나 이미 지워진 토큰, 다른 회원의 토큰도 204 (아무것도 안 지움)
// @Transactional: 테스트마다 끝나면 DB는 롤백된다
// Redis에는 롤백이 적용되지 않으므로, 이 테스트에서 저장된 Refresh Token은 @AfterEach에서 지운다
@SpringBootTest
@AutoConfigureMockMvc
@Transactional
class AuthLogoutTest {

    private static final String PASSWORD = "peach1234";

    @Autowired private MockMvc mockMvc;
    @Autowired private MemberRepository memberRepository;
    @Autowired private SubscriptionRepository subscriptionRepository;
    @Autowired private PasswordEncoder passwordEncoder;
    @Autowired private JwtProvider jwtProvider;
    @Autowired private JwtProperties jwtProperties;
    @Autowired private KeyPair jwtKeyPair;
    @Autowired private RefreshTokenService refreshTokenService;
    @Autowired private StringRedisTemplate redisTemplate;

    private Member member;
    private Member otherMember;

    // 로그인 한 번(기기 하나)으로 받은 토큰
    private record Session(String accessToken, String refreshToken) {
    }

    @BeforeEach
    void createMembers() {
        member = createMember("logout-");
        otherMember = createMember("logout-other-");
    }

    @AfterEach
    void cleanUpRefreshTokens() {
        refreshTokenService.deleteAll(member.getId());
        refreshTokenService.deleteAll(otherMember.getId());
    }

    // ===== 도우미 =====

    // 기존 데이터와 겹치지 않는 테스트 회원 + Free 구독
    private Member createMember(String emailPrefix) {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        Member created = memberRepository.saveAndFlush(new Member(emailPrefix + suffix + "@example.com",
                passwordEncoder.encode(PASSWORD), "o" + suffix, LocalDate.of(2001, 3, 14), null));
        subscriptionRepository.saveAndFlush(Subscription.free(created.getId()));
        return created;
    }

    private Session login(Member target) throws Exception {
        String body = mockMvc.perform(post("/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"email": "%s", "password": "%s"}
                                """.formatted(target.getEmail(), PASSWORD)))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        return new Session(JsonPath.read(body, "$.tokens.accessToken"), JsonPath.read(body, "$.tokens.refreshToken"));
    }

    private ResultActions logout(String accessToken, String refreshToken) throws Exception {
        return mockMvc.perform(post("/auth/logout")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"refreshToken": "%s"}
                        """.formatted(refreshToken)));
    }

    private ResultActions reissue(String refreshToken) throws Exception {
        return mockMvc.perform(post("/auth/reissue")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"refreshToken": "%s"}
                        """.formatted(refreshToken)));
    }

    // 응답의 Refresh Token에 해당하는 Redis 키가 있는지 (refresh:{memberId}:{tokenId})
    private boolean isStored(String refreshToken) {
        RefreshTokenClaims claims = jwtProvider.parseRefreshToken(refreshToken);
        return Boolean.TRUE.equals(
                redisTemplate.hasKey("refresh:" + claims.memberId() + ":" + claims.tokenId()));
    }

    // ===== 성공 (Jira 96 완료 기준) =====

    @Test
    void logout_returns_204_andRemovesThisDevicesRefreshToken() throws Exception {
        Session phone = login(member);

        logout(phone.accessToken(), phone.refreshToken())
                .andExpect(status().isNoContent())
                .andExpect(content().string(""));

        assertThat(isStored(phone.refreshToken())).isFalse();
    }

    @Test
    void afterLogout_reissueWithSameRefreshToken_fails() throws Exception {
        // 완료 기준: 로그아웃 후 이전 Refresh Token으로 재발급하면 실패
        Session phone = login(member);
        logout(phone.accessToken(), phone.refreshToken()).andExpect(status().isNoContent());

        reissue(phone.refreshToken())
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("INVALID_REFRESH_TOKEN"));
    }

    @Test
    void logout_onOneDevice_keepsOtherDeviceLoggedIn() throws Exception {
        // 완료 기준: 다른 기기 세션 처리가 S15P31C109-89 정책(다중 기기 허용)과 일치
        Session phone = login(member);
        Session tablet = login(member);

        logout(phone.accessToken(), phone.refreshToken()).andExpect(status().isNoContent());

        assertThat(isStored(tablet.refreshToken())).isTrue();
        reissue(tablet.refreshToken()).andExpect(status().isOk());
    }

    @Test
    void accessToken_stillWorks_untilExpiry_afterLogout() throws Exception {
        // S15P31C109-89: Access Token은 블랙리스트 없이 만료(최대 30분)까지 유효하다
        Session phone = login(member);
        logout(phone.accessToken(), phone.refreshToken()).andExpect(status().isNoContent());

        // 아직 로그인이 필요한 실제 API가 없어 없는 주소로 확인한다 (인증 통과 → 404, 실패 → 401)
        mockMvc.perform(get("/no-such-path").header(HttpHeaders.AUTHORIZATION, "Bearer " + phone.accessToken()))
                .andExpect(status().isNotFound());
    }

    // ===== 지울 것이 없어도 204 (아무것도 안 지움) =====

    @Test
    void logout_twice_returns_204_both_times() throws Exception {
        Session phone = login(member);

        logout(phone.accessToken(), phone.refreshToken()).andExpect(status().isNoContent());
        logout(phone.accessToken(), phone.refreshToken()).andExpect(status().isNoContent());
    }

    @Test
    void logout_withMalformedRefreshToken_returns_204_andDeletesNothing() throws Exception {
        Session phone = login(member);

        logout(phone.accessToken(), "not-a-jwt").andExpect(status().isNoContent());

        assertThat(isStored(phone.refreshToken())).isTrue();
    }

    @Test
    void logout_withExpiredRefreshToken_returns_204() throws Exception {
        Session phone = login(member);
        JwtProvider expiredIssuer = new JwtProvider(new JwtProperties(jwtProperties.issuer(),
                jwtProperties.accessTokenExpiresIn(), -60, null, null), jwtKeyPair);
        String expired = expiredIssuer.createRefreshToken(member.getId()).token();

        logout(phone.accessToken(), expired).andExpect(status().isNoContent());

        assertThat(isStored(phone.refreshToken())).isTrue();
    }

    @Test
    void logout_withAlreadyRotatedRefreshToken_returns_204_andKeepsNewOne() throws Exception {
        // 재발급으로 이미 바뀐 옛 Refresh Token으로 로그아웃해도 새 토큰은 지우지 않는다
        Session phone = login(member);
        String body = reissue(phone.refreshToken()).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        String newRefreshToken = JsonPath.read(body, "$.refreshToken");

        logout(phone.accessToken(), phone.refreshToken()).andExpect(status().isNoContent());

        assertThat(isStored(newRefreshToken)).isTrue();
    }

    @Test
    void logout_withOtherMembersRefreshToken_returns_204_butDoesNotLogThemOut() throws Exception {
        // 남의 Refresh Token을 보내도 그 회원은 로그아웃되지 않는다
        Session mine = login(member);
        Session others = login(otherMember);

        logout(mine.accessToken(), others.refreshToken()).andExpect(status().isNoContent());

        assertThat(isStored(others.refreshToken())).isTrue();
        assertThat(isStored(mine.refreshToken())).isTrue();
    }

    // ===== 인증·입력값 오류 =====

    @Test
    void logout_withoutAccessToken_returns_401_unauthorized() throws Exception {
        Session phone = login(member);

        mockMvc.perform(post("/auth/logout")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"refreshToken": "%s"}
                                """.formatted(phone.refreshToken())))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("UNAUTHORIZED"));

        assertThat(isStored(phone.refreshToken())).isTrue();
    }

    @Test
    void logout_withExpiredAccessToken_returns_401_accessTokenExpired() throws Exception {
        Session phone = login(member);
        JwtProvider expiredIssuer = new JwtProvider(new JwtProperties(jwtProperties.issuer(), -60,
                jwtProperties.refreshTokenExpiresIn(), null, null), jwtKeyPair);
        String expiredAccess = expiredIssuer.createAccessToken(member.getId(), "MEMBER");

        logout(expiredAccess, phone.refreshToken())
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("ACCESS_TOKEN_EXPIRED"));

        assertThat(isStored(phone.refreshToken())).isTrue();
    }

    @Test
    void logout_withoutRefreshToken_returns_400() throws Exception {
        Session phone = login(member);

        mockMvc.perform(post("/auth/logout")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + phone.accessToken())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.message").value("필수값이 누락되었습니다."));
    }
}
