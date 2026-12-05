package com.peachfive.peachtalk.common.config;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.peachfive.peachtalk.common.exception.ErrorCode;
import com.peachfive.peachtalk.common.security.JwtKeyConfig;
import com.peachfive.peachtalk.common.security.JwtProperties;
import com.peachfive.peachtalk.common.security.JwtProvider;
import com.peachfive.peachtalk.common.security.MemberAccessChecker;
import java.security.KeyPair;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

// 공개 주소는 통과하고, 로그인 필요 주소는 {"code","message"} 형식의 401로 막히는지 확인한다
// JwtProvider·JwtKeyConfig도 함께 띄워 실제 토큰으로 필터 동작까지 확인한다 (키는 local 임시 키)
// controllers 지정: 실제 컨트롤러(AuthController 등)는 띄우지 않고 테스트 전용 컨트롤러만 쓴다
@WebMvcTest(controllers = SecurityConfigTest.TestController.class)
@Import({SecurityConfig.class, JwtProvider.class, JwtKeyConfig.class, SecurityConfigTest.TestController.class})
class SecurityConfigTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JwtProvider jwtProvider;

    @Autowired
    private JwtProperties jwtProperties;

    @Autowired
    private KeyPair jwtKeyPair;

    // WebMvcConfig(관리자 인터셉터)가 필요로 한다. 회원 기능은 이 테스트에서 띄우지 않으므로 가짜로 둔다
    @MockitoBean
    private MemberAccessChecker memberAccessChecker;

    // 테스트 전용 컨트롤러. 실제 서비스 코드에는 없다
    @RestController
    static class TestController {

        @PostMapping("/auth/login")      // 공개 주소
        String login() {
            return "ok";
        }

        @PostMapping("/auth/password-reset/request")   // 공개 주소 (S15P31C109-112)
        String passwordResetRequest() {
            return "ok";
        }

        @PostMapping("/auth/password-reset/confirm")   // 공개 주소 (S15P31C109-112)
        String passwordResetConfirm() {
            return "ok";
        }

        @GetMapping("/members/me")       // 로그인 필요 주소
        String me() {
            return "ok";
        }
    }

    private static String bearer(String token) {
        return "Bearer " + token;
    }

    @Test
    void publicPath_isAccessible_withoutToken() throws Exception {
        mockMvc.perform(post("/auth/login"))
                .andExpect(status().isOk());
    }

    @Test
    void protectedPath_withoutToken_returns_401_unauthorized() throws Exception {
        mockMvc.perform(get("/members/me"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("UNAUTHORIZED"))
                .andExpect(jsonPath("$.message").value(ErrorCode.UNAUTHORIZED.getMessage()));
    }

    @Test
    void protectedPath_withExpiredMark_returns_401_accessTokenExpired() throws Exception {
        // JWT 필터가 만료를 발견했을 때 남기는 표시를 흉내 낸다
        mockMvc.perform(get("/members/me")
                        .requestAttr(SecurityConfig.AUTH_ERROR_ATTRIBUTE, ErrorCode.ACCESS_TOKEN_EXPIRED))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("ACCESS_TOKEN_EXPIRED"));
    }

    @Test
    @WithMockUser   // 인증된 사용자로 요청 (JWT 필터 대신)
    void protectedPath_withAuthenticatedUser_isAccessible() throws Exception {
        mockMvc.perform(get("/members/me"))
                .andExpect(status().isOk());
    }

    @Test
    void passwordResetPaths_areAccessible_withoutToken() throws Exception {
        // 비밀번호를 잊은 사람이 부르므로 로그인 없이 열려 있어야 한다 (S15P31C109-112)
        mockMvc.perform(post("/auth/password-reset/request"))
                .andExpect(status().isOk());
        mockMvc.perform(post("/auth/password-reset/confirm"))
                .andExpect(status().isOk());
    }

    @Test
    void passwordResetPaths_withOtherMethod_areNotPublic() throws Exception {
        mockMvc.perform(get("/auth/password-reset/request"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void publicPath_withOtherMethod_isNotPublic() throws Exception {
        // 공개 경로는 POST만 열려 있다
        mockMvc.perform(get("/auth/login"))
                .andExpect(status().isUnauthorized());
    }

    // ===== 실제 토큰으로 JWT 필터 확인 =====

    @Test
    void protectedPath_withValidAccessToken_isAccessible() throws Exception {
        String token = jwtProvider.createAccessToken(101L, "MEMBER");

        mockMvc.perform(get("/members/me").header(HttpHeaders.AUTHORIZATION, bearer(token)))
                .andExpect(status().isOk());
    }

    @Test
    void protectedPath_withExpiredAccessToken_returns_401_accessTokenExpired() throws Exception {
        // 같은 키·발급자로, 유효기간만 음수로 준 발급기 = 이미 만료된 토큰
        JwtProperties expiredProperties = new JwtProperties(jwtProperties.issuer(), -60,
                jwtProperties.refreshTokenExpiresIn(), null, null);
        String expired = new JwtProvider(expiredProperties, jwtKeyPair).createAccessToken(101L, "MEMBER");

        mockMvc.perform(get("/members/me").header(HttpHeaders.AUTHORIZATION, bearer(expired)))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("ACCESS_TOKEN_EXPIRED"));
    }

    @Test
    void protectedPath_withMalformedToken_returns_401_unauthorized() throws Exception {
        mockMvc.perform(get("/members/me").header(HttpHeaders.AUTHORIZATION, bearer("not-a-jwt")))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("UNAUTHORIZED"));
    }

    @Test
    void protectedPath_withRefreshToken_returns_401_unauthorized() throws Exception {
        // Refresh Token은 API 호출에 쓸 수 없다
        String refreshToken = jwtProvider.createRefreshToken(101L).token();

        mockMvc.perform(get("/members/me").header(HttpHeaders.AUTHORIZATION, bearer(refreshToken)))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("UNAUTHORIZED"));
    }

    @Test
    void protectedPath_withoutBearerPrefix_returns_401_unauthorized() throws Exception {
        String token = jwtProvider.createAccessToken(101L, "MEMBER");

        mockMvc.perform(get("/members/me").header(HttpHeaders.AUTHORIZATION, token))
                .andExpect(status().isUnauthorized());
    }
}
