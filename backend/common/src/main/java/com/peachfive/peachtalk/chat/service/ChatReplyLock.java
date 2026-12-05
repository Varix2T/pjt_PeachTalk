package com.peachfive.peachtalk.chat.service;

import java.time.Duration;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

// 답변 생성 중 중복 요청 잠금 (Redis). S15P31C109-215, 설계: backend/docs/chat-duplicate-request.md 1절
// 선제발화(배치)도 같은 키를 잡는다 (S15P31C109-279, backend/docs/proactive-message.md 4절) → api·batch가 같이 쓰므로 common에 둔다
//
// 캐릭터 이벤트 메시지 발송(배치)도 같은 키를 잡는다 (S15P31C109-418, backend/docs/character-event-message.md 2절)
//
// 키: chat:lock:{conversationId}   값: 잠금을 쥔 쪽 표시 (api는 요청의 clientMessageId, batch는 proactive:{planId}·event:{deliveryId})   TTL: FastAPI 읽기 시간 초과 + 30초
// - SET NX EX: 키가 없을 때만 저장한다. 같은 대화에 두 요청이 동시에 와도 하나만 성공한다
// - TTL이 있어 FastAPI가 응답하지 않거나 서버가 재시작돼도 잠금이 저절로 풀린다
// - 풀 때 값을 확인한다: 내 잠금이 TTL로 먼저 풀리고 다른 요청이 새로 잡았다면 남의 잠금을 지우지 않는다
//   (GET과 DEL 사이에 TTL이 끝나는 아주 짧은 틈은 남지만, 그 경우에도 216의 고유 제약이 이중 저장을 막는다)
// - Redis에 접속하지 못하면 예외가 그대로 올라간다 (api는 503, batch는 그 계획 실패)
@Component
public class ChatReplyLock {

    private static final String KEY_PREFIX = "chat:lock:";
    private static final Duration TTL_MARGIN = Duration.ofSeconds(30);
    // 배치의 선제발화가 쥔 잠금 값 앞부분. api는 이 값을 보고 409 코드를 구분한다
    public static final String PROACTIVE_PREFIX = "proactive:";
    // 배치의 캐릭터 이벤트 메시지 발송이 쥔 잠금 값 앞부분 (값 event:{deliveryId}, S15P31C109-418)
    public static final String EVENT_PREFIX = "event:";

    private final StringRedisTemplate redisTemplate;
    private final Duration ttl;

    public ChatReplyLock(StringRedisTemplate redisTemplate,
                         @Value("${peachtalk.ai.read-timeout}") Duration aiReadTimeout) {
        this.redisTemplate = redisTemplate;
        this.ttl = aiReadTimeout.plus(TTL_MARGIN);
    }

    // 선제발화 계획이 쥘 잠금 값
    public static String proactiveHolder(Long planId) {
        return PROACTIVE_PREFIX + planId;
    }

    // 잠금을 잡으면 true. 이미 다른 쪽이 잡고 있으면 false
    public boolean tryLock(Long conversationId, String holder) {
        return Boolean.TRUE.equals(
                redisTemplate.opsForValue().setIfAbsent(key(conversationId), holder, ttl));
    }

    // 값이 내 holder일 때만 지운다
    public void unlock(Long conversationId, String holder) {
        String key = key(conversationId);
        if (holder.equals(redisTemplate.opsForValue().get(key))) {
            redisTemplate.delete(key);
        }
    }

    // 지금 잠금을 쥔 쪽이 배치(선제발화 또는 캐릭터 이벤트 메시지)인지. 잠금이 없으면 false
    // 둘 다 "캐릭터가 먼저 말을 거는 중"이라 api는 같은 409 코드(CHAT_PROACTIVE_IN_PROGRESS)로 답한다
    public boolean isHeldByBatch(Long conversationId) {
        String value = redisTemplate.opsForValue().get(key(conversationId));
        return value != null && (value.startsWith(PROACTIVE_PREFIX) || value.startsWith(EVENT_PREFIX));
    }

    private static String key(Long conversationId) {
        return KEY_PREFIX + conversationId;
    }
}
