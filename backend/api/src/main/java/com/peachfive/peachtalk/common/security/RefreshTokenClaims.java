package com.peachfive.peachtalk.common.security;

// 검증을 통과한 Refresh Token에서 꺼낸 값. 재발급·로그아웃에서 Redis 키를 찾을 때 쓴다
public record RefreshTokenClaims(Long memberId, String tokenId) {
}
