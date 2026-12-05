package com.peachfive.peachtalk.common.security;

// 새로 발급한 Refresh Token과 그 고유 ID(jti)
// tokenId는 Redis 키(refresh:{memberId}:{tokenId})에 쓴다. 토큰 원문은 저장하지 않는다
public record IssuedRefreshToken(String token, String tokenId) {
}
