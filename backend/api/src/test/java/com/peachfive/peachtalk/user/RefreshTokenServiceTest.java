package com.peachfive.peachtalk.user;

import static org.assertj.core.api.Assertions.assertThat;

import com.peachfive.peachtalk.user.service.RefreshTokenService;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.redis.core.StringRedisTemplate;

// RefreshTokenService를 실제 Redis에 붙여 저장·1회 사용·삭제 규칙을 확인한다
// Redis는 DB 트랜잭션 롤백이 적용되지 않으므로, 만든 키는 @AfterEach에서 직접 지운다
// 회원 ID는 실제 데이터와 겹치지 않는 큰 무작위 값을 쓴다 (Redis 키만 만들고 DB에는 쓰지 않음)
@SpringBootTest
class RefreshTokenServiceTest {

    private static final long REFRESH_EXPIRES_IN = 1209600;   // application.properties의 jwt.refresh-token-expires-in

    @Autowired private RefreshTokenService refreshTokenService;
    @Autowired private StringRedisTemplate redisTemplate;

    private final long memberId = randomMemberId();
    private final long otherMemberId = randomMemberId();

    private static long randomMemberId() {
        return ThreadLocalRandom.current().nextLong(900_000_000_000L, 999_999_999_999L);
    }

    private static String newTokenId() {
        return UUID.randomUUID().toString();
    }

    // 저장 형식(refresh:{memberId}:{tokenId})을 테스트에서도 확인한다
    private boolean exists(long memberId, String tokenId) {
        return Boolean.TRUE.equals(redisTemplate.hasKey("refresh:" + memberId + ":" + tokenId));
    }

    @AfterEach
    void cleanUp() {
        refreshTokenService.deleteAll(memberId);
        refreshTokenService.deleteAll(otherMemberId);
    }

    @Test
    void save_storesKey_withRefreshTtl() {
        String tokenId = newTokenId();

        refreshTokenService.save(memberId, tokenId);

        assertThat(exists(memberId, tokenId)).isTrue();
        // TTL은 Refresh 유효기간(14일). 저장 직후라 몇 초 덜 남을 수 있다
        Long ttl = redisTemplate.getExpire("refresh:" + memberId + ":" + tokenId, TimeUnit.SECONDS);
        assertThat(ttl).isBetween(REFRESH_EXPIRES_IN - 60, REFRESH_EXPIRES_IN);
    }

    @Test
    void consume_succeedsOnlyOnce() {
        String tokenId = newTokenId();
        refreshTokenService.save(memberId, tokenId);

        // 첫 사용은 성공하고 키가 사라진다 → 같은 토큰으로 다시 쓰면 실패 (회전 후 이전 토큰 재사용 불가)
        assertThat(refreshTokenService.consume(memberId, tokenId)).isTrue();
        assertThat(exists(memberId, tokenId)).isFalse();
        assertThat(refreshTokenService.consume(memberId, tokenId)).isFalse();
    }

    @Test
    void consume_unknownToken_fails() {
        assertThat(refreshTokenService.consume(memberId, newTokenId())).isFalse();
    }

    @Test
    void consume_withOtherMembersId_fails() {
        // 다른 회원의 회원 ID로는 같은 tokenId라도 찾을 수 없다
        String tokenId = newTokenId();
        refreshTokenService.save(memberId, tokenId);

        assertThat(refreshTokenService.consume(otherMemberId, tokenId)).isFalse();
        assertThat(exists(memberId, tokenId)).isTrue();
    }

    @Test
    void multipleDevices_areStoredSeparately_andDeleteRemovesOnlyOne() {
        // 다중 기기: 기기마다 tokenId가 달라 따로 저장되고, 로그아웃은 그 기기만 지운다
        String phone = newTokenId();
        String tablet = newTokenId();
        refreshTokenService.save(memberId, phone);
        refreshTokenService.save(memberId, tablet);

        refreshTokenService.delete(memberId, phone);

        assertThat(exists(memberId, phone)).isFalse();
        assertThat(exists(memberId, tablet)).isTrue();
    }

    @Test
    void deleteAll_removesAllDevicesOfMember_only() {
        String first = newTokenId();
        String second = newTokenId();
        String othersToken = newTokenId();
        refreshTokenService.save(memberId, first);
        refreshTokenService.save(memberId, second);
        refreshTokenService.save(otherMemberId, othersToken);

        refreshTokenService.deleteAll(memberId);

        assertThat(exists(memberId, first)).isFalse();
        assertThat(exists(memberId, second)).isFalse();
        // 다른 회원의 토큰은 그대로
        assertThat(exists(otherMemberId, othersToken)).isTrue();
    }

    @Test
    void deleteAll_withNoTokens_doesNothing() {
        refreshTokenService.deleteAll(memberId);
    }
}
