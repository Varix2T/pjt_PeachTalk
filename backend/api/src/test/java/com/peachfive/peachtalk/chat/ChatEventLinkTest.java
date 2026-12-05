package com.peachfive.peachtalk.chat;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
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
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.annotation.Transactional;

// 캐릭터 이벤트 공지 메시지의 event 필드 (S15P31C109-418)
// 이력·대화 목록이 이벤트 메시지에는 { link } (링크 없으면 link: null)를, 일반 메시지에는 null을 준다
// 앱은 event가 있으면 말풍선 위에 공지 표시를 붙이고 음성 버튼을 숨긴다
// @Transactional: 테스트마다 끝나면 DB는 롤백된다
@SpringBootTest
@AutoConfigureMockMvc
@Transactional
class ChatEventLinkTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private MemberRepository memberRepository;
    @Autowired private CharacterRepository characterRepository;
    @Autowired private ConversationRepository conversationRepository;
    @Autowired private MessageRepository messageRepository;
    @Autowired private JwtProvider jwtProvider;
    @Autowired private JdbcTemplate jdbcTemplate;

    private Member member;
    private Long characterId;
    private Long conversationId;

    @BeforeEach
    void setUp() {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        member = memberRepository.saveAndFlush(new Member("chatevent-" + suffix + "@example.com",
                "hashed", "e" + suffix, LocalDate.of(2001, 3, 14), null));
        characterId = characterRepository.findAll().getFirst().getId();
        conversationId = conversationRepository.saveAndFlush(new Conversation(member.getId(), characterId)).getId();
    }

    private Long event(String linkUrl, String linkLabel) {
        return jdbcTemplate.queryForObject("""
                INSERT INTO character_events (character_id, title, body, link_url, link_label, send_at, status)
                VALUES (?, '공지', '본문', ?, ?, now(), 'DONE') RETURNING id
                """, Long.class, characterId, linkUrl, linkLabel);
    }

    private MockHttpServletRequestBuilder authorized(MockHttpServletRequestBuilder request) {
        return request.header(HttpHeaders.AUTHORIZATION,
                "Bearer " + jwtProvider.createAccessToken(member.getId(), member.getRole().name()));
    }

    @Test
    void messages_eventOnlyOnEventMessages_linkWhenPresent() throws Exception {
        messageRepository.saveAndFlush(new Message(conversationId, MessageRole.ASSISTANT, "일반 답변"));
        messageRepository.saveAndFlush(Message.characterEvent(conversationId, "MV 나왔어!",
                event("https://example.com/mv", "MV 보기")));
        messageRepository.saveAndFlush(Message.characterEvent(conversationId, "곧 컴백해!", event(null, null)));

        // 오래된 순
        mockMvc.perform(authorized(get("/chats/{characterId}/messages", characterId)))
                .andExpect(status().isOk())
                // 일반 메시지: 공지 아님
                .andExpect(jsonPath("$.items[0].event").isEmpty())
                // 링크 있는 공지
                .andExpect(jsonPath("$.items[1].sender").value("ai"))
                .andExpect(jsonPath("$.items[1].event.link.url").value("https://example.com/mv"))
                .andExpect(jsonPath("$.items[1].event.link.label").value("MV 보기"))
                // 링크 없는 공지도 공지로 표시된다
                .andExpect(jsonPath("$.items[2].event").exists())
                .andExpect(jsonPath("$.items[2].event.link").isEmpty());
    }

    // 공지는 음성으로 만들지 않는다. 플랜·한도를 보기 전에 400으로 막아 차감도 없다
    @Test
    void voice_onEventMessage_returns400NotSupported() throws Exception {
        Message notice = messageRepository.saveAndFlush(Message.characterEvent(conversationId, "MV 나왔어!",
                event(null, null)));

        mockMvc.perform(authorized(post("/chats/{characterId}/messages/{messageId}/voice", characterId, notice.getId())))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VOICE_NOT_SUPPORTED"));
    }

    @Test
    void chatList_lastEventMessageHasEvent() throws Exception {
        messageRepository.saveAndFlush(Message.characterEvent(conversationId, "MV 나왔어!",
                event("https://example.com/mv", "MV 보기")));

        mockMvc.perform(authorized(get("/chats")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].lastMessage.text").value("MV 나왔어!"))
                .andExpect(jsonPath("$[0].lastMessage.event.link.url").value("https://example.com/mv"));
    }
}
