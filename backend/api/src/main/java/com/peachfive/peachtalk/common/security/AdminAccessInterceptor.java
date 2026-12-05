package com.peachfive.peachtalk.common.security;

import com.peachfive.peachtalk.common.exception.BusinessException;
import com.peachfive.peachtalk.common.exception.ErrorCode;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.servlet.HandlerInterceptor;

// 관리자 API(/api/admin/**) 요청마다 DB 기준으로 관리자인지 다시 확인한다 (S15P31C109-329)
// SecurityConfig는 토큰의 역할만 보므로, 권한 회수·탈퇴·이용 제한이 토큰 만료 전에도 바로 적용되도록 여기서 막는다
// 던진 예외는 GlobalExceptionHandler가 {code, message}로 바꾼다
// 등록은 WebMvcConfig가 한다 (SecurityConfig.ADMIN_PATH_PATTERN과 같은 경로)
public class AdminAccessInterceptor implements HandlerInterceptor {

    private final MemberAccessChecker memberAccessChecker;

    public AdminAccessInterceptor(MemberAccessChecker memberAccessChecker) {
        this.memberAccessChecker = memberAccessChecker;
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        // SecurityConfig가 관리자 토큰만 통과시키므로 보통은 오지 않는다. 설정이 바뀌어도 열리지 않도록 막아 둔다
        if (authentication == null || !(authentication.getPrincipal() instanceof LoginMember loginMember)) {
            throw new BusinessException(ErrorCode.UNAUTHORIZED);
        }
        memberAccessChecker.checkAdmin(loginMember.memberId());
        return true;
    }
}
