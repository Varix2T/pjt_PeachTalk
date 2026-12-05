package com.peachfive.peachtalk.user.dto;

// 토큰 응답. 로그인·회원가입·재발급이 같이 쓴다. 만료는 초 단위
public record TokenResponse(
        String accessToken,
        String refreshToken,
        String tokenType,
        long accessTokenExpiresIn,
        long refreshTokenExpiresIn) {

    public static TokenResponse bearer(String accessToken, String refreshToken,
                                       long accessTokenExpiresIn, long refreshTokenExpiresIn) {
        return new TokenResponse(accessToken, refreshToken, "Bearer",
                accessTokenExpiresIn, refreshTokenExpiresIn);
    }
}
