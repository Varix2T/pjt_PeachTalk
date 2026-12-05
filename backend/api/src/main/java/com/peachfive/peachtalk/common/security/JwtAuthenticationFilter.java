package com.peachfive.peachtalk.common.security;

import com.peachfive.peachtalk.common.config.SecurityConfig;
import com.peachfive.peachtalk.common.exception.ErrorCode;
import io.jsonwebtoken.ExpiredJwtException;
import io.jsonwebtoken.JwtException;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.springframework.http.HttpHeaders;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

// Authorization: Bearer <토큰>을 확인해 로그인 상태로 표시한다
// 토큰이 없거나 잘못됐으면 그냥 통과시키고, 막을지는 SecurityConfig의 주소 규칙이 정한다
// @Component를 붙이지 않는다: 붙이면 Spring Boot가 일반 서블릿 필터로도 등록해 요청마다 두 번 돈다
public class JwtAuthenticationFilter extends OncePerRequestFilter {

    private static final String BEARER_PREFIX = "Bearer ";

    private final JwtProvider jwtProvider;

    public JwtAuthenticationFilter(JwtProvider jwtProvider) {
        this.jwtProvider = jwtProvider;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                                    FilterChain filterChain) throws ServletException, IOException {
        String token = resolveToken(request);
        if (token != null) {
            try {
                LoginMember loginMember = jwtProvider.parseAccessToken(token);
                var authentication = UsernamePasswordAuthenticationToken.authenticated(
                        loginMember, null, loginMember.authorities());
                SecurityContextHolder.getContext().setAuthentication(authentication);
            } catch (ExpiredJwtException e) {
                // 보호된 주소면 SecurityConfig가 ACCESS_TOKEN_EXPIRED로 응답한다 (앱은 이 코드를 보고 재발급)
                request.setAttribute(SecurityConfig.AUTH_ERROR_ATTRIBUTE, ErrorCode.ACCESS_TOKEN_EXPIRED);
            } catch (JwtException | IllegalArgumentException e) {
                // 위조·형식 오류: 로그인 안 한 요청으로 본다 → 보호된 주소면 401 UNAUTHORIZED
            }
        }
        filterChain.doFilter(request, response);
    }

    // "Bearer " 뒤의 토큰만 꺼낸다. 헤더가 없거나 형식이 다르면 null
    private String resolveToken(HttpServletRequest request) {
        String header = request.getHeader(HttpHeaders.AUTHORIZATION);
        if (header == null || !header.startsWith(BEARER_PREFIX)) {
            return null;
        }
        return header.substring(BEARER_PREFIX.length());
    }
}
