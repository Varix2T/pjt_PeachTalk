package com.peachfive.peachtalk.common.config;

import com.peachfive.peachtalk.common.exception.ErrorCode;
import com.peachfive.peachtalk.common.response.ErrorResponse;
import com.peachfive.peachtalk.common.security.JwtAuthenticationFilter;
import com.peachfive.peachtalk.common.security.JwtProvider;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import tools.jackson.databind.json.JsonMapper;

// 로그인 없이 쓸 수 있는 주소와 인증 실패 응답을 정한다
@Configuration
public class SecurityConfig {

    // JWT 필터가 인증 실패 원인을 남겨 두는 요청 속성 이름 (토큰 만료 구분용)
    public static final String AUTH_ERROR_ATTRIBUTE = "authErrorCode";

    // 로그인 없이 호출하는 API
    private static final String[] PUBLIC_POST_PATHS = {
            "/auth/signup",
            "/auth/login",
            "/auth/reissue",
            "/auth/password-reset/request",  // 비밀번호 재설정 코드 요청 (S15P31C109-112)
            "/auth/password-reset/confirm"   // 비밀번호 재설정 (S15P31C109-112)
    };

    // 관리자 API (context-path 포함 /api/admin/**). 이 경로로 시작하는 컨트롤러는 자동으로 관리자 전용이 된다 (S15P31C109-329)
    public static final String ADMIN_PATH_PATTERN = "/admin/**";

    private final JsonMapper jsonMapper;
    private final JwtProvider jwtProvider;

    public SecurityConfig(JsonMapper jsonMapper, JwtProvider jwtProvider) {
        this.jsonMapper = jsonMapper;
        this.jwtProvider = jwtProvider;
    }

    @Bean
    public SecurityFilterChain securityFilterChain(HttpSecurity http) throws Exception {
        return http
                // JWT 방식
                .csrf(AbstractHttpConfigurer::disable)
                .formLogin(AbstractHttpConfigurer::disable)
                .httpBasic(AbstractHttpConfigurer::disable)
                .logout(AbstractHttpConfigurer::disable)
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))

                // 공개 주소만 열고, 관리자 API는 토큰의 역할이 ADMIN이어야 하며, 나머지는 로그인 필요
                // 토큰의 역할은 Access 만료(최대 30분)까지 남으므로 DB의 role은 관리자 인터셉터가 요청마다 다시 확인한다
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers("/health", "/error").permitAll()
                        .requestMatchers(HttpMethod.POST, PUBLIC_POST_PATHS).permitAll()
                        .requestMatchers(ADMIN_PATH_PATTERN).hasRole("ADMIN")
                        .anyRequest().authenticated())

                // 인증 실패(401): 토큰 만료면 ACCESS_TOKEN_EXPIRED, 그 밖에는 UNAUTHORIZED
                // 권한 없음(403): 로그인했지만 관리자가 아님 → ADMIN_REQUIRED (역할 검사는 관리자 경로에만 있다)
                .exceptionHandling(exception -> exception
                        .authenticationEntryPoint((request, response, e) ->
                                writeError(response, resolveAuthError(request)))
                        .accessDeniedHandler((request, response, e) ->
                                writeError(response, ErrorCode.ADMIN_REQUIRED)))

                // 요청마다 Bearer 토큰을 확인해 로그인 상태로 표시한다
                .addFilterBefore(new JwtAuthenticationFilter(jwtProvider),
                        UsernamePasswordAuthenticationFilter.class)
                .build();
    }

    @Bean
    public PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder();
    }

    private ErrorCode resolveAuthError(HttpServletRequest request) {
        Object code = request.getAttribute(AUTH_ERROR_ATTRIBUTE);
        return code instanceof ErrorCode errorCode ? errorCode : ErrorCode.UNAUTHORIZED;
    }

    private void writeError(HttpServletResponse response, ErrorCode errorCode) throws IOException {
        response.setStatus(errorCode.getStatus().value());
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        jsonMapper.writeValue(response.getWriter(), ErrorResponse.of(errorCode));
    }
}
