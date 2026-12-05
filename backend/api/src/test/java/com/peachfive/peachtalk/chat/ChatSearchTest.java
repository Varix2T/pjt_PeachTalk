package com.peachfive.peachtalk.chat;

import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.nullValue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import com.peachfive.peachtalk.character.repository.CharacterRepository;
import com.peachfive.peachtalk.chat.entity.Conversation;
import com.peachfive.peachtalk.chat.entity.Message;
import com.peachfive.peachtalk.chat.entity.MessageRole;
import com.peachfive.peachtalk.chat.repository.ConversationRepository;
import com.peachfive.peachtalk.chat.repository.MessageRepository;
import com.peachfive.peachtalk.common.security.JwtProvider;
import com.peachfive.peachtalk.user.entity.Member;
import com.peachfive.peachtalk.user.repository.MemberRepository;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpHeaders;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.annotation.Transactional;

// 대화 검색 GET /chats/{characterId}/messages/search
// 로컬 PostgreSQL에 실제로 ILIKE 쿼리를 날린다. @Transactional: 테스트마다 끝나면 DB는 롤백된다
@SpringBootTest
@AutoConfigureMockMvc
@Transactional
class ChatSearchTest {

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
        return memberRepository.saveAndFlush(new Member("search-" + suffix + "@example.com",
                "hashed", "s" + suffix, LocalDate.of(2001, 3, 14), null));
    }

    private Message save(Long conversationId, MessageRole role, String text) {
        return messageRepository.saveAndFlush(new Message(conversationId, role, text));
    }

    private ResultActions search(String query) throws Exception {
        return mockMvc.perform(get("/chats/{characterId}/messages/search", characterId)
                .param("q", query)
                .header(HttpHeaders.AUTHORIZATION,
                        "Bearer " + jwtProvider.createAccessToken(member.getId(), member.getRole().name())));
    }

    private static String id(Message message) {
        return String.valueOf(message.getId());
    }

    // ===== 성공 =====

    @Test
    void search_findsUserAndAiMessagesNewestFirst() throws Exception {
        Message userMessage = save(conversationId, MessageRole.USER, "나 우울해서 빵 샀어");
        save(conversationId, MessageRole.ASSISTANT, "어떤 일이 있었어?");
        Message aiMessage = save(conversationId, MessageRole.ASSISTANT, "무슨 빵 샀는지 궁금하다");

        search("빵")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[*].id").value(contains(id(aiMessage), id(userMessage))))
                .andExpect(jsonPath("$.items[0].sender").value("ai"))
                .andExpect(jsonPath("$.items[1].sender").value("user"))
                .andExpect(jsonPath("$.nextCursor").value(nullValue()));
    }

    @Test
    void search_ignoresCaseAndSurroundingSpaces() throws Exception {
        Message message = save(conversationId, MessageRole.USER, "Peach Girls 노래 좋아");

        search("  peach  ")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[*].id").value(contains(id(message))));
    }

    @Test
    void search_excludesBlockedMessages() throws Exception {
        Message blocked = save(conversationId, MessageRole.USER, "빵 이야기 차단됨");
        blocked.block();
        messageRepository.saveAndFlush(blocked);
        Message normal = save(conversationId, MessageRole.USER, "빵 이야기 정상");

        search("빵")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[*].id").value(contains(id(normal))));
    }

    // %와 _는 ILIKE 와일드카드라서, 글자 그대로 찾도록 이스케이프해야 한다
    @Test
    void search_treatsPercentAndUnderscoreAsPlainText() throws Exception {
        Message percent = save(conversationId, MessageRole.USER, "배터리 100% 충전");
        save(conversationId, MessageRole.USER, "배터리 1000 충전");
        Message underscore = save(conversationId, MessageRole.USER, "아이디는 peach_01");
        save(conversationId, MessageRole.USER, "아이디는 peachX01");

        search("100%")
                .andExpect(jsonPath("$.items[*].id").value(contains(id(percent))));
        search("peach_")
                .andExpect(jsonPath("$.items[*].id").value(contains(id(underscore))));
    }

    @Test
    void search_doesNotIncludeOtherMembersConversation() throws Exception {
        Member other = createMember();
        Long otherConversationId = conversationRepository.saveAndFlush(
                new Conversation(other.getId(), characterId)).getId();
        save(otherConversationId, MessageRole.USER, "남의 빵 이야기");
        Message mine = save(conversationId, MessageRole.USER, "내 빵 이야기");

        search("빵")
                .andExpect(jsonPath("$.items[*].id").value(contains(id(mine))));
    }

    @Test
    void search_pagesWithCursor() throws Exception {
        Message oldest = save(conversationId, MessageRole.USER, "빵 1");
        Message middle = save(conversationId, MessageRole.USER, "빵 2");
        Message newest = save(conversationId, MessageRole.USER, "빵 3");
        String token = jwtProvider.createAccessToken(member.getId(), member.getRole().name());

        String firstPage = mockMvc.perform(get("/chats/{characterId}/messages/search", characterId)
                        .param("q", "빵").param("limit", "2")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andExpect(jsonPath("$.items[*].id").value(contains(id(newest), id(middle))))
                .andExpect(jsonPath("$.nextCursor").value(id(middle)))
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);

        mockMvc.perform(get("/chats/{characterId}/messages/search", characterId)
                        .param("q", "빵").param("limit", "2")
                        .param("cursor", JsonPath.<String>read(firstPage, "$.nextCursor"))
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andExpect(jsonPath("$.items[*].id").value(contains(id(oldest))))
                .andExpect(jsonPath("$.nextCursor").value(nullValue()));
    }

    // ===== 실패 =====

    @Test
    void search_blankQuery_returns400() throws Exception {
        search("   ")
                .andExpect(status().isBadRequest());
    }

    @Test
    void search_withoutQueryParam_returns400() throws Exception {
        mockMvc.perform(get("/chats/{characterId}/messages/search", characterId)
                        .header(HttpHeaders.AUTHORIZATION,
                                "Bearer " + jwtProvider.createAccessToken(member.getId(), member.getRole().name())))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
    }
}
