package com.peachfive.peachtalk.chat;

import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.nullValue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.peachfive.peachtalk.character.repository.CharacterRepository;
import com.peachfive.peachtalk.chat.entity.Conversation;
import com.peachfive.peachtalk.chat.entity.Message;
import com.peachfive.peachtalk.chat.entity.MessageRole;
import com.peachfive.peachtalk.chat.repository.ConversationRepository;
import com.peachfive.peachtalk.chat.repository.MessageRepository;
import com.peachfive.peachtalk.common.security.JwtProvider;
import com.peachfive.peachtalk.user.entity.Member;
import com.peachfive.peachtalk.user.repository.MemberRepository;
import java.time.LocalDate;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpHeaders;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.annotation.Transactional;

// 검색 결과 주변 대화 GET /chats/{characterId}/messages/{messageId}/context
// 와 그 nextCursor를 받아 더 최신 메시지를 이어 불러오는 GET /chats/{characterId}/messages?after=
// @Transactional: 테스트마다 끝나면 DB는 롤백된다
@SpringBootTest
@AutoConfigureMockMvc
@Transactional
class ChatContextTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private MemberRepository memberRepository;
    @Autowired private CharacterRepository characterRepository;
    @Autowired private ConversationRepository conversationRepository;
    @Autowired private MessageRepository messageRepository;
    @Autowired private JwtProvider jwtProvider;

    private Member member;
    private Long characterId;
    private Long conversationId;

    @BeforeEach
    void createConversation() {
        member = createMember();
        characterId = characterRepository.findAll().getFirst().getId();
        conversationId = conversationRepository.saveAndFlush(new Conversation(member.getId(), characterId)).getId();
    }

    private Member createMember() {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        return memberRepository.saveAndFlush(new Member("context-" + suffix + "@example.com",
                "hashed", "c" + suffix, LocalDate.of(2001, 3, 14), null));
    }

    private Message save(Long conversationId, String text) {
        return messageRepository.saveAndFlush(new Message(conversationId, MessageRole.USER, text));
    }

    private Message saveBlocked(String text) {
        Message message = save(conversationId, text);
        message.block();
        return messageRepository.saveAndFlush(message);
    }

    private MockHttpServletRequestBuilder authorized(MockHttpServletRequestBuilder request) {
        return request.header(HttpHeaders.AUTHORIZATION,
                "Bearer " + jwtProvider.createAccessToken(member.getId(), member.getRole().name()));
    }

    private MockHttpServletRequestBuilder context(Message target) {
        return authorized(get("/chats/{characterId}/messages/{messageId}/context", characterId, target.getId()));
    }

    private static String id(Message message) {
        return String.valueOf(message.getId());
    }

    // ===== context =====

    @Test
    void context_returnsTargetWithMessagesAroundOldestFirst() throws Exception {
        save(conversationId, "1");
        Message m2 = save(conversationId, "2");
        Message target = save(conversationId, "3 비타민");
        Message m4 = save(conversationId, "4");
        save(conversationId, "5");

        mockMvc.perform(context(target).param("limit", "1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[*].id").value(contains(id(m2), id(target), id(m4))))
                .andExpect(jsonPath("$.previousCursor").value(id(m2)))
                .andExpect(jsonPath("$.nextCursor").value(id(m4)));
    }

    @Test
    void context_noMoreMessagesOnEitherSide_cursorsAreNull() throws Exception {
        Message m1 = save(conversationId, "1");
        Message target = save(conversationId, "2 비타민");
        Message m3 = save(conversationId, "3");

        mockMvc.perform(context(target))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[*].id").value(contains(id(m1), id(target), id(m3))))
                .andExpect(jsonPath("$.previousCursor").value(nullValue()))
                .andExpect(jsonPath("$.nextCursor").value(nullValue()));
    }

    @Test
    void context_excludesBlockedMessages() throws Exception {
        Message m1 = save(conversationId, "1");
        saveBlocked("차단됨");
        Message target = save(conversationId, "2 비타민");

        mockMvc.perform(context(target))
                .andExpect(jsonPath("$.items[*].id").value(contains(id(m1), id(target))));
    }

    @Test
    void context_blockedTarget_returns404() throws Exception {
        Message blocked = saveBlocked("차단된 비타민");

        mockMvc.perform(context(blocked))
                .andExpect(status().isNotFound());
    }

    @Test
    void context_otherMembersMessage_returns404() throws Exception {
        Member other = createMember();
        Long otherConversationId = conversationRepository.saveAndFlush(
                new Conversation(other.getId(), characterId)).getId();
        Message othersMessage = save(otherConversationId, "남의 비타민");

        mockMvc.perform(context(othersMessage))
                .andExpect(status().isNotFound());
    }

    // ===== 이력 after: context의 nextCursor로 더 최신 메시지 이어 불러오기 =====

    @Test
    void messagesAfter_returnsNewerMessagesOldestFirst() throws Exception {
        Message m1 = save(conversationId, "1");
        Message m2 = save(conversationId, "2");
        Message m3 = save(conversationId, "3");
        Message m4 = save(conversationId, "4");

        mockMvc.perform(authorized(get("/chats/{characterId}/messages", characterId))
                        .param("after", id(m1)).param("limit", "2"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[*].id").value(contains(id(m2), id(m3))))
                .andExpect(jsonPath("$.nextCursor").value(id(m3)));

        mockMvc.perform(authorized(get("/chats/{characterId}/messages", characterId))
                        .param("after", id(m3)).param("limit", "2"))
                .andExpect(jsonPath("$.items[*].id").value(contains(id(m4))))
                .andExpect(jsonPath("$.nextCursor").value(nullValue()));
    }

    @Test
    void messages_withBothCursorAndAfter_returns400() throws Exception {
        Message m1 = save(conversationId, "1");

        mockMvc.perform(authorized(get("/chats/{characterId}/messages", characterId))
                        .param("cursor", id(m1)).param("after", id(m1)))
                .andExpect(status().isBadRequest());
    }
}
