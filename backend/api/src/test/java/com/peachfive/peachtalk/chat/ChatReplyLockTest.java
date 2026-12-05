package com.peachfive.peachtalk.chat;

import static org.assertj.core.api.Assertions.assertThat;

import com.peachfive.peachtalk.chat.service.ChatReplyLock;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.redis.core.StringRedisTemplate;

// 답변 생성 중 잠금(S15P31C109-215)을 실제 Redis에 붙여 확인한다. 설계: backend/docs/chat-duplicate-request.md 1절
// Redis는 DB 트랜잭션 롤백이 적용되지 않으므로, 만든 키는 @AfterEach에서 직접 지운다
// 대화 ID는 실제 데이터와 겹치지 않는 큰 무작위 값을 쓴다 (Redis 키만 만들고 DB에는 쓰지 않음)
@SpringBootTest
class ChatReplyLockTest {

    private static final long LOCK_TTL_SECONDS = 60;   // peachtalk.ai.read-timeout(30초) + 30초

    @Autowired private ChatReplyLock chatReplyLock;
    @Autowired private StringRedisTemplate redisTemplate;

    private final long conversationId = ThreadLocalRandom.current().nextLong(900_000_000_000L, 999_999_999_999L);

    private String key() {
        return "chat:lock:" + conversationId;
    }

    @AfterEach
    void cleanUp() {
        redisTemplate.delete(key());
    }

    @Test
    void tryLock_succeedsOnlyWhileNobodyHoldsIt() {
        assertThat(chatReplyLock.tryLock(conversationId, "msg-1")).isTrue();
        // 같은 대화에 다른 메시지가 오면 잡지 못한다
        assertThat(chatReplyLock.tryLock(conversationId, "msg-2")).isFalse();
    }

    @Test
    void tryLock_storesClientMessageIdWithTtl() {
        chatReplyLock.tryLock(conversationId, "msg-1");

        assertThat(redisTemplate.opsForValue().get(key())).isEqualTo("msg-1");
        // 잠금은 FastAPI가 응답하지 않아도 TTL이 지나면 저절로 풀린다. 저장 직후라 몇 초 덜 남을 수 있다
        Long ttl = redisTemplate.getExpire(key(), TimeUnit.SECONDS);
        assertThat(ttl).isBetween(LOCK_TTL_SECONDS - 10, LOCK_TTL_SECONDS);
    }

    @Test
    void unlock_releasesLock_soNextMessageCanTakeIt() {
        chatReplyLock.tryLock(conversationId, "msg-1");

        chatReplyLock.unlock(conversationId, "msg-1");

        assertThat(redisTemplate.hasKey(key())).isFalse();
        assertThat(chatReplyLock.tryLock(conversationId, "msg-2")).isTrue();
    }

    // 내 잠금이 TTL로 먼저 풀리고 다른 요청이 새로 잡은 뒤라면, 남의 잠금을 지우면 안 된다
    @Test
    void unlock_withOtherClientMessageId_keepsLock() {
        chatReplyLock.tryLock(conversationId, "msg-1");

        chatReplyLock.unlock(conversationId, "msg-2");

        assertThat(redisTemplate.opsForValue().get(key())).isEqualTo("msg-1");
    }

    @Test
    void unlock_whenNotLocked_doesNothing() {
        chatReplyLock.unlock(conversationId, "msg-1");

        assertThat(redisTemplate.hasKey(key())).isFalse();
    }
}
