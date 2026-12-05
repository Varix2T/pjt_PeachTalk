package com.peachfive.peachtalk.chat;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.peachfive.peachtalk.character.repository.CharacterRepository;
import com.peachfive.peachtalk.chat.entity.Conversation;
import com.peachfive.peachtalk.chat.repository.ConversationRepository;
import com.peachfive.peachtalk.chat.repository.MessageRepository;
import com.peachfive.peachtalk.common.security.JwtProvider;
import com.peachfive.peachtalk.user.entity.Member;
import com.peachfive.peachtalk.user.repository.MemberRepository;
import java.time.Duration;
import java.time.LocalDate;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.annotation.Transactional;

// 답변 생성 중 중복 요청 차단 (S15P31C109-215). 설계: backend/docs/chat-duplicate-request.md 1절·3절
// 가짜 AI(FakeAiClient)는 바로 답하므로 "답변 생성 중"은 Redis에 잠금 키를 미리 넣어 흉내 낸다
// @Transactional: 테스트마다 끝나면 DB는 롤백된다. Redis 키는 롤백되지 않으므로 @AfterEach에서 지운다
@SpringBootTest(properties = "peachtalk.ai.client=fake")
@AutoConfigureMockMvc
@Transactional
class ChatDuplicateRequestTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private MemberRepository memberRepository;
    @Autowired private CharacterRepository characterRepository;
    @Autowired private ConversationRepository conversationRepository;
    @Autowired private MessageRepository messageRepository;
    @Autowired private StringRedisTemplate redisTemplate;
    @Autowired private JwtProvider jwtProvider;

    private Member member;
    private Long characterId;
    private Long conversationId;

    @BeforeEach
    void createConversation() {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        member = memberRepository.saveAndFlush(new Member("lock-" + suffix + "@example.com",
                "hashed", "l" + suffix, LocalDate.of(2001, 3, 14), null));
        characterId = characterRepository.findAll().getFirst().getId();
        conversationId = conversationRepository.saveAndFlush(new Conversation(member.getId(), characterId)).getId();
    }

    @AfterEach
    void cleanUp() {
        redisTemplate.delete(lockKey());
    }

    private String lockKey() {
        return "chat:lock:" + conversationId;
    }

    private MockHttpServletRequestBuilder authorized(MockHttpServletRequestBuilder request) {
        return request.header(HttpHeaders.AUTHORIZATION,
                "Bearer " + jwtProvider.createAccessToken(member.getId(), member.getRole().name()));
    }

    private ResultActions send(String text) throws Exception {
        return mockMvc.perform(authorized(post("/chats/{characterId}/messages", characterId))
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"text": "%s", "clientMessageId": "%s"}
                        """.formatted(text, UUID.randomUUID())));
    }

    @Test
    void send_whileReplyInProgress_returns409AndSavesNothing() throws Exception {
        // 이전 메시지에 답하는 중 (잠금을 다른 요청이 잡고 있음)
        redisTemplate.opsForValue().set(lockKey(), "previous-message", Duration.ofSeconds(60));

        send("또 보내기")
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("CHAT_REPLY_IN_PROGRESS"))
                .andExpect(jsonPath("$.message").value("이전 메시지에 답하는 중이에요. 잠시 후 다시 보내 주세요."));

        // 사용자 메시지도 저장하지 않고, 남의 잠금은 그대로 둔다
        assertThat(messageRepository.findAll().stream()
                .filter(m -> m.getConversationId().equals(conversationId))).isEmpty();
        assertThat(redisTemplate.opsForValue().get(lockKey())).isEqualTo("previous-message");
    }

    @Test
    void send_whileProactiveInProgress_returns409WithProactiveCode() throws Exception {
        // 배치 서버가 이 대화방에 선제발화를 만드는 중 (잠금 값이 proactive:{planId}, S15P31C109-279)
        redisTemplate.opsForValue().set(lockKey(), "proactive:1", Duration.ofSeconds(60));

        send("또 보내기")
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("CHAT_PROACTIVE_IN_PROGRESS"))
                .andExpect(jsonPath("$.message").value("캐릭터가 먼저 말을 거는 중이에요. 잠시 후 다시 보내 주세요."));

        // 배치의 잠금은 그대로 둔다
        assertThat(redisTemplate.opsForValue().get(lockKey())).isEqualTo("proactive:1");
    }

    @Test
    void send_whileCharacterEventInProgress_returns409WithProactiveCode() throws Exception {
        // 배치 서버가 이 대화방에 캐릭터 이벤트 메시지를 넣는 중 (잠금 값이 event:{deliveryId}, S15P31C109-418)
        // 앱에는 선제발화와 같은 코드로 알린다 (둘 다 "캐릭터가 먼저 말 거는 중")
        redisTemplate.opsForValue().set(lockKey(), "event:7", Duration.ofSeconds(60));

        send("또 보내기")
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("CHAT_PROACTIVE_IN_PROGRESS"));

        assertThat(messageRepository.findAll().stream()
                .filter(m -> m.getConversationId().equals(conversationId))).isEmpty();
        assertThat(redisTemplate.opsForValue().get(lockKey())).isEqualTo("event:7");
    }

    @Test
    void send_afterAnswer_releasesLock_soNextMessageSucceeds() throws Exception {
        send("안녕").andExpect(status().isOk());

        assertThat(redisTemplate.hasKey(lockKey())).isFalse();
        send("또 안녕").andExpect(status().isOk());
    }

    // 차단·오류로 끝나도 잠금은 바로 풀려야 한다
    @Test
    void send_afterInputBlocked_releasesLock() throws Exception {
        send("[입력차단] 나쁜 말").andExpect(status().isBadRequest());

        assertThat(redisTemplate.hasKey(lockKey())).isFalse();
    }

    @Test
    void send_afterOutputBlocked_releasesLock() throws Exception {
        send("[출력차단] 이상한 말").andExpect(status().isBadGateway());

        assertThat(redisTemplate.hasKey(lockKey())).isFalse();
    }
}
