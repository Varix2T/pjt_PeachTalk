package com.peachfive.peachtalk.common.security;

import java.util.List;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;

// 토큰에서 꺼낸 로그인 회원(memberId, role). 컨트롤러에서 @AuthenticationPrincipal로 받는다
public record LoginMember(Long memberId, String role) {

    // Spring Security 권한 이름
    public List<GrantedAuthority> authorities() {
        return List.of(new SimpleGrantedAuthority("ROLE_" + role));
    }
}
