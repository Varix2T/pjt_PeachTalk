package com.peachfive.peachtalk.chat;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.peachfive.peachtalk.character.repository.CharacterRepository;
import com.peachfive.peachtalk.chat.entity.Conversation;
import com.peachfive.peachtalk.chat.entity.Message;
import com.peachfive.peachtalk.chat.entity.MessageEmotion;
import com.peachfive.peachtalk.chat.entity.MessageRole;
import com.peachfive.peachtalk.chat.repository.ConversationRepository;
import com.peachfive.peachtalk.chat.repository.MessageRepository;
import com.peachfive.peachtalk.common.security.JwtProvider;
import com.peachfive.peachtalk.user.entity.Member;
import com.peachfive.peachtalk.user.repository.MemberRepository;
import jakarta.persistence.EntityManager;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpHeaders;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.annotation.Transactional;

// 채팅 메시지 응답의 음성 상태 voiceState (S15P31C109-328)
// 이력·검색·context·대화 목록·대화방 열기가 모두 message_voices 상태를 VOICE-2와 같은 규칙으로 내려준다
// 판정 규칙의 경우별 확인은 VoiceStateReaderTest. 여기서는 각 API가 상태를 채우는지 본다
// @Transactional: 테스트마다 끝나면 DB는 롤백된다
@SpringBootTest
@AutoConfigureMockMvc
@Transactional
class ChatVoiceStateTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private MemberRepository memberRepository;
    @Autowired private CharacterRepository characterRepository;
    @Autowired private ConversationRepository conversationRepository;
    @Autowired private MessageRepository messageRepository;
    @Autowired private JwtProvider jwtProvider;
    @Autowired private JdbcTemplate jdbcTemplate;
    @Autowired private EntityManager entityManager;

    private Member member;
    private Long characterId;
    private Long conversationId;

    @BeforeEach
    void setUp() {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        member = memberRepository.saveAndFlush(new Member("chatvoice-" + suffix + "@example.com",
                "hashed", "v" + suffix, LocalDate.of(2001, 3, 14), null));
        characterId = characterRepository.findAll().getFirst().getId();
        conversationId = conversationRepository.saveAndFlush(new Conversation(member.getId(), characterId)).getId();
    }

    // ── 도우미 ─────────────────────────────

    private Message userMessage(String text) {
        return messageRepository.saveAndFlush(new Message(conversationId, MessageRole.USER, text));
    }

    private Message answer(String text) {
        return messageRepository.saveAndFlush(
                new Message(conversationId, MessageRole.ASSISTANT, text, MessageEmotion.HAPPY));
    }

    private void voiceRow(Message message, String status, OffsetDateTime requestedAt) {
        entityManager.flush();
        jdbcTemplate.update("INSERT INTO message_voices (message_id, status, voice_id, storage_key, requested_at) "
                        + "VALUES (?, ?, 'niah_voice', ?, ?)",
                message.getId(), status, "READY".equals(status) ? "chat-audio/1/" + message.getId() + ".wav" : null,
                requestedAt);
        entityManager.clear();
    }

    private MockHttpServletRequestBuilder authorized(MockHttpServletRequestBuilder request) {
        return request.header(HttpHeaders.AUTHORIZATION,
                "Bearer " + jwtProvider.createAccessToken(member.getId(), member.getRole().name()));
    }

    // ── 이력 ─────────────────────────────

    // 사용자 메시지는 none, AI 답변은 음성 상태대로 (요청 없음·완료·합성 중·멈춤·실패)
    @Test
    void messages_fillVoiceStatePerMessage() throws Exception {
        OffsetDateTime now = OffsetDateTime.now();
        userMessage("안녕");
        answer("없음");
        voiceRow(answer("완료"), "READY", now.minusMinutes(10));
        voiceRow(answer("합성 중"), "GENERATING", now.minusSeconds(10));
        voiceRow(answer("멈춤"), "GENERATING", now.minusMinutes(4));
        voiceRow(answer("실패"), "FAILED", now.minusMinutes(1));

        // 오래된 순
        mockMvc.perform(authorized(get("/chats/{characterId}/messages", characterId)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].sender").value("user"))
                .andExpect(jsonPath("$.items[0].voiceState").value("none"))
                .andExpect(jsonPath("$.items[1].voiceState").value("none"))
                .andExpect(jsonPath("$.items[2].voiceState").value("ready"))
                .andExpect(jsonPath("$.items[3].voiceState").value("generating"))
                .andExpect(jsonPath("$.items[4].voiceState").value("failed"))
                .andExpect(jsonPath("$.items[5].voiceState").value("failed"));
    }

    // 이전 페이지(cursor)·이후 페이지(after)도 같은 방식으로 채운다
    @Test
    void olderAndNewerPages_fillVoiceState() throws Exception {
        Message first = answer("첫 답변");
        voiceRow(first, "READY", OffsetDateTime.now().minusMinutes(10));
        Message middle = userMessage("중간");
        Message last = answer("마지막 답변");
        voiceRow(last, "READY", OffsetDateTime.now().minusMinutes(1));

        mockMvc.perform(authorized(get("/chats/{characterId}/messages", characterId)
                        .param("cursor", String.valueOf(middle.getId()))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].id").value(String.valueOf(first.getId())))
                .andExpect(jsonPath("$.items[0].voiceState").value("ready"));

        mockMvc.perform(authorized(get("/chats/{characterId}/messages", characterId)
                        .param("after", String.valueOf(middle.getId()))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].id").value(String.valueOf(last.getId())))
                .andExpect(jsonPath("$.items[0].voiceState").value("ready"));
    }

    // ── 검색·context ─────────────────────────────

    @Test
    void search_fillsVoiceState() throws Exception {
        voiceRow(answer("벚꽃 보러 가자"), "READY", OffsetDateTime.now().minusMinutes(1));

        mockMvc.perform(authorized(get("/chats/{characterId}/messages/search", characterId).param("q", "벚꽃")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].voiceState").value("ready"));
    }

    @Test
    void context_fillsVoiceState() throws Exception {
        userMessage("앞");
        Message target = answer("가운데");
        voiceRow(target, "GENERATING", OffsetDateTime.now().minusSeconds(5));

        mockMvc.perform(authorized(get("/chats/{characterId}/messages/{messageId}/context", characterId, target.getId())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].voiceState").value("none"))
                .andExpect(jsonPath("$.items[1].voiceState").value("generating"));
    }

    // ── 대화 목록·대화방 열기 ─────────────────────────────

    @Test
    void chatList_lastMessageHasVoiceState() throws Exception {
        userMessage("안녕");
        voiceRow(answer("반가워"), "READY", OffsetDateTime.now().minusMinutes(1));

        mockMvc.perform(authorized(get("/chats")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].lastMessage.voiceState").value("ready"));
    }

    @Test
    void open_existingRoom_lastMessageHasVoiceState() throws Exception {
        voiceRow(answer("반가워"), "FAILED", OffsetDateTime.now().minusMinutes(1));

        mockMvc.perform(authorized(post("/chats/{characterId}", characterId)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.lastMessage.voiceState").value("failed"));
    }
}
