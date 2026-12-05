package com.peachfive.peachtalk.common;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.peachfive.peachtalk.common.config.SecurityConfig;
import com.peachfive.peachtalk.common.security.JwtKeyConfig;
import com.peachfive.peachtalk.common.security.JwtProvider;
import com.peachfive.peachtalk.common.security.MemberAccessChecker;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

// @WebMvcTest(컨트롤러): 앱 전체가 아니라 이 컨트롤러 하나만 띄워서 테스트한다
// @Import(SecurityConfig): 실제 보안 설정을 적용해 /health가 로그인 없이 열리는지도 함께 확인한다
// SecurityConfig가 JWT 필터를 쓰므로 JwtProvider·JwtKeyConfig도 함께 띄운다
@WebMvcTest(HealthController.class)
@Import({SecurityConfig.class, JwtProvider.class, JwtKeyConfig.class})
class HealthControllerTest {

    // MockMvc: 가짜 HTTP 요청을 보내는 도구
    @Autowired
    private MockMvc mockMvc;

    // WebMvcConfig(관리자 인터셉터)가 필요로 한다. 회원 기능은 이 테스트에서 띄우지 않으므로 가짜로 둔다
    @MockitoBean
    private MemberAccessChecker memberAccessChecker;

    @Test
    void health_returns_200_and_up() throws Exception {
        mockMvc.perform(get("/health"))                        // perform(요청): 요청을 보낸다. get("/health")는 GET 요청 만들기. /api 접두사는 테스트에서 자동 제외
                .andExpect(status().isOk())                    // andExpect(조건): 응답 검사. status().isOk()는 200인지
                .andExpect(jsonPath("$.status").value("UP"));  // jsonPath("$.status").value("UP"): 응답 JSON의 status 값이 UP인지. $는 jsonPath 문법상 항상 붙임
    }
}
