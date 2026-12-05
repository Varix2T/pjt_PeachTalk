package com.peachfive.peachtalk.user.service;

import com.peachfive.peachtalk.common.security.JwtProperties;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import org.springframework.data.redis.core.Cursor;
import org.springframework.data.redis.core.ScanOptions;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

// Refresh Token 저장소 (Redis). 재발급(95)·로그아웃(96)·탈퇴(111)·비밀번호 재설정(112)에서 사용한다
//
// 키: refresh:{memberId}:{tokenId}   값: "1"   TTL: Refresh 유효기간(14일)
// - 다중 기기 허용: 로그인할 때마다 tokenId가 달라 기기별로 따로 저장된다
// - 토큰 원문은 저장하지 않는다. 서명 검증 + tokenId 확인으로 충분하고, Redis가 유출돼도 토큰을 쓸 수 없다
// - 만료된 키는 Redis TTL로 자동 삭제되므로 별도 정리 작업은 없다
// - Redis에 접속하지 못하면 예외가 그대로 올라가 요청이 실패한다 (저장 못 한 토큰을 발급한 것처럼 응답하지 않는다)
@Service
public class RefreshTokenService {

    private static final String KEY_PREFIX = "refresh:";
    private static final String STORED_VALUE = "1";
    private static final int SCAN_COUNT = 100;

    private final StringRedisTemplate redisTemplate;
    private final JwtProperties jwtProperties;

    public RefreshTokenService(StringRedisTemplate redisTemplate, JwtProperties jwtProperties) {
        this.redisTemplate = redisTemplate;
        this.jwtProperties = jwtProperties;
    }

    // 로그인·회원가입·재발급 때 새 Refresh Token을 저장한다
    public void save(Long memberId, String tokenId) {
        redisTemplate.opsForValue().set(key(memberId, tokenId), STORED_VALUE,
                Duration.ofSeconds(jwtProperties.refreshTokenExpiresIn()));
    }

    // 재발급(회전) 때 사용. 키를 지우는 데 성공한 호출만 true
    // 같은 Refresh Token으로 두 요청이 동시에 와도 하나만 성공한다 (한 번만 쓸 수 있음)
    // 키가 없으면(이미 사용·로그아웃·만료) false
    public boolean consume(Long memberId, String tokenId) {
        return Boolean.TRUE.equals(redisTemplate.delete(key(memberId, tokenId)));
    }

    // 로그아웃(96): 그 기기의 Refresh Token만 지운다
    public void delete(Long memberId, String tokenId) {
        redisTemplate.delete(key(memberId, tokenId));
    }

    // 탈퇴·이용 제한·비밀번호 변경: 그 회원의 모든 기기 Refresh Token을 지운다
    // KEYS 대신 SCAN을 써서 Redis 전체를 멈추지 않는다
    public void deleteAll(Long memberId) {
        ScanOptions options = ScanOptions.scanOptions()
                .match(KEY_PREFIX + memberId + ":*")
                .count(SCAN_COUNT)
                .build();
        List<String> keys = new ArrayList<>();
        try (Cursor<String> cursor = redisTemplate.scan(options)) {
            cursor.forEachRemaining(keys::add);
        }
        if (!keys.isEmpty()) {
            redisTemplate.delete(keys);
        }
    }

    private static String key(Long memberId, String tokenId) {
        return KEY_PREFIX + memberId + ":" + tokenId;
    }
}
