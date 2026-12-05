package com.peachfive.peachtalk.common.config;

import com.peachfive.peachtalk.common.security.AdminAccessInterceptor;
import com.peachfive.peachtalk.common.security.MemberAccessChecker;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

// Spring MVC 설정. 관리자 API에 DB 기준 권한 확인 인터셉터를 건다 (S15P31C109-329)
// 경로는 context-path(/api)를 뺀 값이라 SecurityConfig와 같은 패턴을 쓴다
@Configuration
public class WebMvcConfig implements WebMvcConfigurer {

    private final MemberAccessChecker memberAccessChecker;

    public WebMvcConfig(MemberAccessChecker memberAccessChecker) {
        this.memberAccessChecker = memberAccessChecker;
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(new AdminAccessInterceptor(memberAccessChecker))
                .addPathPatterns(SecurityConfig.ADMIN_PATH_PATTERN);
    }
}
