package com.peachfive.peachtalk.common.security;

import org.springframework.boot.context.properties.ConfigurationProperties;

// application.properties의 jwt.* 값을 담는다. 유효기간 단위는 초
@ConfigurationProperties("jwt")
public record JwtProperties(
        String issuer,
        long accessTokenExpiresIn,
        long refreshTokenExpiresIn,
        String privateKey,
        String publicKey) {
}
