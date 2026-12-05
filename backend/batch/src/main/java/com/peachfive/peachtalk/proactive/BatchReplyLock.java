package com.peachfive.peachtalk.proactive;

import java.time.Duration;
import java.util.List;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;

/**
 * Batch-only adapter; keeps the API's chat:lock key and proactive:/event: holder contract.
 * BATCH_BUSY: 다른 배치 작업(선제발화 proactive:, 캐릭터 이벤트 메시지 event:, S15P31C109-418)이 쥔 잠금.
 * USER_BUSY: 사용자의 채팅 요청(답변 생성 중)이 쥔 잠금.
 */
@Component
public class BatchReplyLock {
    public enum State { ACQUIRED, BATCH_BUSY, USER_BUSY }
    private static final DefaultRedisScript<Long> ACQUIRE = new DefaultRedisScript<>("""
            if redis.call('SET', KEYS[1], ARGV[1], 'NX', 'PX', ARGV[2]) then return 0 end
            local holder = redis.call('GET', KEYS[1])
            if holder and (string.sub(holder, 1, 10) == 'proactive:' or string.sub(holder, 1, 6) == 'event:') then return 1 end
            return 2
            """, Long.class);
    private static final DefaultRedisScript<Long> RELEASE = new DefaultRedisScript<>("""
            if redis.call('GET', KEYS[1]) == ARGV[1] then return redis.call('DEL', KEYS[1]) end
            return 0
            """, Long.class);
    private final StringRedisTemplate redis;
    private final long ttlMillis;

    public BatchReplyLock(StringRedisTemplate redis,
                          @Value("${peachtalk.ai.read-timeout}") Duration timeout) {
        this.redis = redis;
        this.ttlMillis = timeout.plusSeconds(30).toMillis();
    }

    public State acquire(Long conversationId, String holder) {
        Long result = redis.execute(ACQUIRE, List.of(key(conversationId)), holder, Long.toString(ttlMillis));
        if (result == null) throw new IllegalStateException("Redis lock result missing");
        return switch (result.intValue()) {
            case 0 -> State.ACQUIRED;
            case 1 -> State.BATCH_BUSY;
            case 2 -> State.USER_BUSY;
            default -> throw new IllegalStateException("Unexpected Redis lock result");
        };
    }

    public void unlock(Long conversationId, String holder) {
        redis.execute(RELEASE, List.of(key(conversationId)), holder);
    }

    private String key(Long id) { return "chat:lock:" + id; }
}
