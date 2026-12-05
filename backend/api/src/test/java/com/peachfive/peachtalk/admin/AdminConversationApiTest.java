package com.peachfive.peachtalk.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.nullValue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.peachfive.peachtalk.chat.entity.Conversation;
import com.peachfive.peachtalk.chat.entity.Message;
import com.peachfive.peachtalk.chat.entity.MessageEmotion;
import com.peachfive.peachtalk.chat.entity.MessageRole;
import com.peachfive.peachtalk.chat.repository.ConversationRepository;
import com.peachfive.peachtalk.chat.repository.MessageRepository;
import com.peachfive.peachtalk.common.security.JwtProvider;
import com.peachfive.peachtalk.subscription.entity.Subscription;
import com.peachfive.peachtalk.subscription.repository.SubscriptionRepository;
import com.peachfive.peachtalk.user.entity.Member;
import com.peachfive.peachtalk.user.repository.MemberRepository;
import jakarta.persistence.EntityManager;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpHeaders;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.annotation.Transactional;

// 관리자 대화 조회 API (S15P31C109-341)를 실제 앱 설정·로컬 DB로 확인한다
// GET /api/admin/members/{memberId}/conversations, GET /api/admin/conversations/{conversationId}/messages
// 읽기 전용이다. 수정·삭제 API가 없다는 것도 확인한다
// @Transactional: 테스트마다 끝나면 DB는 롤백된다
@SpringBootTest
@AutoConfigureMockMvc
@Transactional
class AdminConversationApiTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private MemberRepository memberRepository;
    @Autowired private SubscriptionRepository subscriptionRepository;
    @Autowired private ConversationRepository conversationRepository;
    @Autowired private MessageRepository messageRepository;
    @Autowired private JdbcTemplate jdbcTemplate;
    @Autowired private JwtProvider jwtProvider;
    @Autowired private EntityManager entityManager;

    private String adminToken;
    private Member fan;            // 대화가 있는 회원
    private Member quiet;          // 대화가 없는 회원
    private Long firstCharacterId;
    private String firstCharacterName;
    private Long secondCharacterId;
    private Conversation talk;     // fan × 첫 캐릭터. 메시지 5개
    private Conversation empty;    // fan × 둘째 캐릭터. 메시지 없음
    private Message hello;         // USER
    private Message reply;         // ASSISTANT, 감정 HAPPY
    private Message blocked;       // USER, 차단됨
    private Message proactive;     // ASSISTANT, 선제발화로 보낸 메시지
    private Message last;          // USER

    @BeforeEach
    void setUp() {
        Member admin = createMember("admin");
        jdbcTemplate.update("UPDATE members SET role = 'ADMIN' WHERE id = ?", admin.getId());
        adminToken = jwtProvider.createAccessToken(admin.getId(), "ADMIN");
        fan = createMember("fan");
        quiet = createMember("quiet");

        List<Map<String, Object>> characters =
                jdbcTemplate.queryForList("SELECT id, name FROM characters ORDER BY id LIMIT 2");
        firstCharacterId = ((Number) characters.get(0).get("id")).longValue();
        firstCharacterName = (String) characters.get(0).get("name");
        secondCharacterId = ((Number) characters.get(1).get("id")).longValue();

        talk = conversationRepository.saveAndFlush(new Conversation(fan.getId(), firstCharacterId));
        empty = conversationRepository.saveAndFlush(new Conversation(fan.getId(), secondCharacterId));

        hello = messageRepository.saveAndFlush(Message.user(talk.getId(), "안녕!", "client-1"));
        reply = messageRepository.saveAndFlush(
                new Message(talk.getId(), MessageRole.ASSISTANT, "안녕, 반가워!", MessageEmotion.HAPPY));
        Message toBlock = Message.user(talk.getId(), "차단될 말", "client-2");
        toBlock.block();
        blocked = messageRepository.saveAndFlush(toBlock);
        proactive = messageRepository.saveAndFlush(
                new Message(talk.getId(), MessageRole.ASSISTANT, "뭐 하고 있어?", MessageEmotion.NEUTRAL));
        jdbcTemplate.update("""
                INSERT INTO proactive_plans (conversation_id, send_at, status, trigger_type, sent_message_id)
                VALUES (?, now(), 'SENT', 'IDLE', ?)
                """, talk.getId(), proactive.getId());
        last = messageRepository.saveAndFlush(Message.user(talk.getId(), "밥 먹고 있었어", "client-3"));
        entityManager.clear();
    }

    private Member createMember(String prefix) {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        Member created = memberRepository.saveAndFlush(new Member(prefix + "-" + suffix + "@example.com",
                "hashed", prefix.charAt(0) + suffix, LocalDate.of(2001, 3, 14), null));
        subscriptionRepository.saveAndFlush(Subscription.free(created.getId()));
        return created;
    }

    private ResultActions getAs(String token, String path) throws Exception {
        return mockMvc.perform(get(path).header(HttpHeaders.AUTHORIZATION, "Bearer " + token));
    }

    private ResultActions messages(String query) throws Exception {
        return getAs(adminToken, "/admin/conversations/" + talk.getId() + "/messages" + query);
    }

    // ===== 회원의 대화방 목록 =====

    @Test
    void conversations_listsRoomsWithCountAndLastMessageTime_recentFirst() throws Exception {
        getAs(adminToken, "/admin/members/" + fan.getId() + "/conversations")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(2)))
                // 최근에 대화한 방이 먼저, 메시지가 없는 방은 뒤
                .andExpect(jsonPath("$[0].id").value(talk.getId()))
                .andExpect(jsonPath("$[0].characterId").value(firstCharacterId))
                .andExpect(jsonPath("$[0].characterName").value(firstCharacterName))
                // 차단된 메시지도 센다 (관리자는 전부 본다)
                .andExpect(jsonPath("$[0].messageCount").value(5))
                .andExpect(jsonPath("$[0].lastMessageAt").exists())
                .andExpect(jsonPath("$[1].id").value(empty.getId()))
                .andExpect(jsonPath("$[1].messageCount").value(0))
                .andExpect(jsonPath("$[1].lastMessageAt").isEmpty());
    }

    @Test
    void conversations_memberWithoutRooms_returnsEmptyList() throws Exception {
        getAs(adminToken, "/admin/members/" + quiet.getId() + "/conversations")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(0)));
    }

    @Test
    void conversations_unknownMember_returns_404() throws Exception {
        getAs(adminToken, "/admin/members/999999999/conversations")
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("NOT_FOUND"));
    }

    // ===== 메시지 목록 =====

    @Test
    void messages_returnsNewestFirst_withRoomInfo() throws Exception {
        messages("")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.conversation.id").value(talk.getId()))
                .andExpect(jsonPath("$.conversation.memberId").value(fan.getId()))
                .andExpect(jsonPath("$.conversation.memberNickname").value(fan.getNickname()))
                .andExpect(jsonPath("$.conversation.characterId").value(firstCharacterId))
                .andExpect(jsonPath("$.conversation.characterName").value(firstCharacterName))
                .andExpect(jsonPath("$.page").value(0))
                .andExpect(jsonPath("$.size").value(50))
                .andExpect(jsonPath("$.totalElements").value(5))
                .andExpect(jsonPath("$.items", hasSize(5)))
                // 최신 메시지가 먼저 (id 내림차순)
                .andExpect(jsonPath("$.items[0].id").value(last.getId()))
                .andExpect(jsonPath("$.items[4].id").value(hello.getId()))
                .andExpect(jsonPath("$.items[4].role").value("USER"))
                .andExpect(jsonPath("$.items[4].text").value("안녕!"))
                .andExpect(jsonPath("$.items[4].status").value("NORMAL"))
                .andExpect(jsonPath("$.items[4].createdAt").exists());
    }

    @Test
    void messages_showBlockedEmotionAndProactiveMarks() throws Exception {
        String byId = "$.items[?(@.id == %d)]";
        messages("")
                .andExpect(status().isOk())
                // 차단된 메시지도 본문과 함께 내보내고 상태로 구분한다 (앱에는 나가지 않는 메시지)
                .andExpect(jsonPath(byId.formatted(blocked.getId()) + ".status").value("BLOCKED"))
                .andExpect(jsonPath(byId.formatted(blocked.getId()) + ".text").value("차단될 말"))
                // 캐릭터 답변의 감정
                .andExpect(jsonPath(byId.formatted(reply.getId()) + ".role").value("ASSISTANT"))
                .andExpect(jsonPath(byId.formatted(reply.getId()) + ".emotion").value("HAPPY"))
                // 선제발화로 보낸 메시지만 표시가 붙는다
                .andExpect(jsonPath(byId.formatted(proactive.getId()) + ".proactive").value(true))
                .andExpect(jsonPath(byId.formatted(reply.getId()) + ".proactive").value(false))
                .andExpect(jsonPath(byId.formatted(hello.getId()) + ".proactive").value(false))
                // 이벤트로 보낸 메시지가 아니면 event는 null
                // (필터 경로는 배열로 나오므로 [null]인지 본다)
                .andExpect(jsonPath(byId.formatted(reply.getId()) + ".event").value(contains(nullValue())));
    }

    // 캐릭터 이벤트로 보낸 메시지에는 이벤트 ID·제목이 붙는다 (418)
    @Test
    void messages_showCharacterEventMark() throws Exception {
        Long eventId = jdbcTemplate.queryForObject("""
                INSERT INTO character_events (character_id, title, body, send_at, status)
                VALUES (?, '컴백 공지', '곧 만나요', now(), 'DONE') RETURNING id
                """, Long.class, firstCharacterId);
        Message eventMessage = messageRepository.saveAndFlush(
                Message.characterEvent(talk.getId(), "곧 만나요", eventId));
        entityManager.clear();

        messages("")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].id").value(eventMessage.getId()))
                .andExpect(jsonPath("$.items[0].role").value("ASSISTANT"))
                .andExpect(jsonPath("$.items[0].proactive").value(false))
                .andExpect(jsonPath("$.items[0].event.id").value(eventId))
                .andExpect(jsonPath("$.items[0].event.title").value("컴백 공지"));
    }

    @Test
    void messages_pagination() throws Exception {
        messages("?size=2&page=0")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements").value(5))
                .andExpect(jsonPath("$.items", hasSize(2)))
                .andExpect(jsonPath("$.items[0].id").value(last.getId()))
                .andExpect(jsonPath("$.items[1].id").value(proactive.getId()));

        messages("?size=2&page=2")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items", hasSize(1)))
                .andExpect(jsonPath("$.items[0].id").value(hello.getId()));
    }

    @Test
    void messages_emptyRoom_returnsNoItems() throws Exception {
        getAs(adminToken, "/admin/conversations/" + empty.getId() + "/messages")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements").value(0))
                .andExpect(jsonPath("$.items", hasSize(0)))
                .andExpect(jsonPath("$.conversation.characterId").value(secondCharacterId));
    }

    @Test
    void messages_invalidPageOrSize_returns_400() throws Exception {
        messages("?page=-1").andExpect(status().isBadRequest());
        messages("?size=0").andExpect(status().isBadRequest());
        messages("?size=101").andExpect(status().isBadRequest());
    }

    @Test
    void messages_unknownConversation_returns_404() throws Exception {
        getAs(adminToken, "/admin/conversations/999999999/messages")
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("NOT_FOUND"));
    }

    // ===== 읽기 전용 =====

    @Test
    void reading_doesNotChangeAnything_andThereIsNoWriteApi() throws Exception {
        messages("").andExpect(status().isOk());
        getAs(adminToken, "/admin/members/" + fan.getId() + "/conversations").andExpect(status().isOk());

        // 관리자가 읽어도 회원의 "읽은 위치"는 바뀌지 않는다
        entityManager.flush();
        assertThat(jdbcTemplate.queryForObject(
                "SELECT last_read_message_id FROM conversations WHERE id = ?", Long.class, talk.getId())).isNull();
        assertThat(jdbcTemplate.queryForObject(
                "SELECT count(*) FROM messages WHERE conversation_id = ?", Long.class, talk.getId())).isEqualTo(5);

        // 메시지를 고치거나 지우는 관리자 API는 없다
        String messagePath = "/admin/conversations/" + talk.getId() + "/messages/" + hello.getId();
        mockMvc.perform(delete(messagePath).header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken))
                .andExpect(status().is4xxClientError());
        mockMvc.perform(patch(messagePath).header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken))
                .andExpect(status().is4xxClientError());
        assertThat(jdbcTemplate.queryForObject(
                "SELECT count(*) FROM messages WHERE id = ?", Long.class, hello.getId())).isEqualTo(1);
    }

    // ===== 권한 =====

    @Test
    void memberToken_returns_403_evenForOwnConversation() throws Exception {
        // 본인 대화라도 관리자 API로는 볼 수 없다
        String fanToken = jwtProvider.createAccessToken(fan.getId(), "MEMBER");

        getAs(fanToken, "/admin/members/" + fan.getId() + "/conversations")
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("ADMIN_REQUIRED"));
        getAs(fanToken, "/admin/conversations/" + talk.getId() + "/messages")
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("ADMIN_REQUIRED"));
    }

    @Test
    void withoutToken_returns_401() throws Exception {
        mockMvc.perform(get("/admin/conversations/" + talk.getId() + "/messages"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("UNAUTHORIZED"));
    }
}
