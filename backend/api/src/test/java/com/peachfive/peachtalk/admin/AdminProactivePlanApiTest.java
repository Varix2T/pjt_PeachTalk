package com.peachfive.peachtalk.admin;

import static org.hamcrest.Matchers.hasSize;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.peachfive.peachtalk.admin.dto.AdminEmailMask;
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

// 관리자 선제발화 계획·발송 내역 조회 API (S15P31C109-362)를 실제 앱 설정·로컬 DB로 확인한다
// GET /api/admin/proactive-plans. 읽기 전용이다
// 로컬 DB에 다른 계획이 있을 수 있다. 이 테스트의 계획은 보낼 시각을 아주 과거(예정)·아주 미래(지난 기록)로 넣어
// 정렬의 맨 앞에 오게 한다 (예정은 빠른 순, 나머지는 최근 순)
// @Transactional: 테스트마다 끝나면 DB는 롤백된다
@SpringBootTest
@AutoConfigureMockMvc
@Transactional
class AdminProactivePlanApiTest {

    private static final String LONG_TEXT = "오늘 뭐 했어? ".repeat(20);   // 100자를 넘는 메시지

    @Autowired private MockMvc mockMvc;
    @Autowired private MemberRepository memberRepository;
    @Autowired private ConversationRepository conversationRepository;
    @Autowired private MessageRepository messageRepository;
    @Autowired private JdbcTemplate jdbcTemplate;
    @Autowired private JwtProvider jwtProvider;
    @Autowired private EntityManager entityManager;

    private String adminToken;
    private Member fan;
    private Long firstCharacterId;
    private String firstCharacterName;
    private String secondCharacterName;
    private Conversation firstTalk;    // fan × 첫 캐릭터
    private Conversation secondTalk;   // fan × 둘째 캐릭터
    private Message sentMessage;       // 선제발화로 보낸 메시지
    private Long plannedSoon;          // 예정, IDLE, 가장 먼저 나감
    private Long plannedLater;         // 예정, SCHEDULE
    private Long sent;                 // 보냄, 답장 받음
    private Long skipped;
    private Long canceled;

    @BeforeEach
    void setUp() {
        Member admin = createMember("admin");
        jdbcTemplate.update("UPDATE members SET role = 'ADMIN' WHERE id = ?", admin.getId());
        adminToken = jwtProvider.createAccessToken(admin.getId(), "ADMIN");
        fan = createMember("fan");

        List<Map<String, Object>> characters =
                jdbcTemplate.queryForList("SELECT id, name FROM characters ORDER BY id LIMIT 2");
        firstCharacterId = ((Number) characters.get(0).get("id")).longValue();
        firstCharacterName = (String) characters.get(0).get("name");
        Long secondCharacterId = ((Number) characters.get(1).get("id")).longValue();
        secondCharacterName = (String) characters.get(1).get("name");

        firstTalk = conversationRepository.saveAndFlush(new Conversation(fan.getId(), firstCharacterId));
        secondTalk = conversationRepository.saveAndFlush(new Conversation(fan.getId(), secondCharacterId));
        sentMessage = messageRepository.saveAndFlush(
                new Message(firstTalk.getId(), MessageRole.ASSISTANT, LONG_TEXT, MessageEmotion.HAPPY));

        plannedSoon = insertPlan(firstTalk, "2000-01-01T09:00:00+09:00", "PLANNED", "IDLE", null, false);
        plannedLater = insertPlan(secondTalk, "2000-01-02T09:00:00+09:00", "PLANNED", "SCHEDULE", null, false);
        sent = insertPlan(firstTalk, "2999-01-03T09:00:00+09:00", "SENT", "IDLE", sentMessage.getId(), true);
        skipped = insertPlan(firstTalk, "2999-01-02T09:00:00+09:00", "SKIPPED", "IDLE", null, false);
        canceled = insertPlan(secondTalk, "2999-01-01T09:00:00+09:00", "CANCELED", "IDLE", null, false);
        // 역할을 SQL로 바꿨으므로, 메모리에 남은 회원(MEMBER)을 비워 관리자 확인이 DB를 다시 읽게 한다
        entityManager.clear();
    }

    private Member createMember(String prefix) {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        return memberRepository.saveAndFlush(new Member(prefix + "-" + suffix + "@example.com",
                "hashed", prefix.charAt(0) + suffix, LocalDate.of(2001, 3, 14), null));
    }

    // 일정 기반(SCHEDULE) 계획은 일정 ID·버전이 있어야 한다 (V18 제약). 다른 계획과 겹치지 않게 큰 값을 쓴다
    private Long insertPlan(Conversation conversation, String sendAt, String status, String triggerType,
                            Long sentMessageId, boolean replied) {
        Long scheduleId = "SCHEDULE".equals(triggerType) ? 9_000_000_000L + conversation.getId() : null;
        return jdbcTemplate.queryForObject("""
                INSERT INTO proactive_plans
                    (conversation_id, send_at, status, trigger_type, schedule_id, schedule_version, sent_message_id, replied)
                VALUES (?, ?::timestamptz, ?, ?, ?, ?, ?, ?)
                RETURNING id
                """, Long.class, conversation.getId(), sendAt, status, triggerType,
                scheduleId, scheduleId, sentMessageId, replied);
    }

    private ResultActions getAdmin(String query) throws Exception {
        return mockMvc.perform(get("/admin/proactive-plans" + query)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken));
    }

    private static String byId(Long id) {
        return "$.items[?(@.id == " + id + ")]";
    }

    @Test
    void default_showsPlannedSoonestFirst() throws Exception {
        getAdmin("")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.page").value(0))
                .andExpect(jsonPath("$.size").value(20))
                // 보낼 시각이 빠른 계획이 먼저
                .andExpect(jsonPath("$.items[0].id").value(plannedSoon))
                .andExpect(jsonPath("$.items[1].id").value(plannedLater))
                .andExpect(jsonPath("$.items[0].status").value("PLANNED"))
                .andExpect(jsonPath("$.items[0].triggerType").value("IDLE"))
                .andExpect(jsonPath("$.items[0].conversationId").value(firstTalk.getId()))
                .andExpect(jsonPath("$.items[0].memberId").value(fan.getId()))
                .andExpect(jsonPath("$.items[0].memberEmail").value(AdminEmailMask.mask(fan.getEmail())))
                .andExpect(jsonPath("$.items[0].memberNickname").value(fan.getNickname()))
                .andExpect(jsonPath("$.items[0].characterId").value(firstCharacterId))
                .andExpect(jsonPath("$.items[0].characterName").value(firstCharacterName))
                .andExpect(jsonPath("$.items[0].sendAt").exists())
                // 아직 보내지 않았으므로 보낸 시각·메시지가 없다
                .andExpect(jsonPath("$.items[0].sentAt").isEmpty())
                .andExpect(jsonPath("$.items[0].sentMessageId").isEmpty())
                .andExpect(jsonPath("$.items[0].messagePreview").isEmpty())
                .andExpect(jsonPath("$.items[0].replied").value(false))
                .andExpect(jsonPath("$.items[1].triggerType").value("SCHEDULE"))
                .andExpect(jsonPath("$.items[1].characterName").value(secondCharacterName))
                // 지난 기록은 예정 목록에 나오지 않는다
                .andExpect(jsonPath(byId(sent), hasSize(0)))
                .andExpect(jsonPath(byId(skipped), hasSize(0)))
                .andExpect(jsonPath(byId(canceled), hasSize(0)));
    }

    @Test
    void sent_showsSentTimeMessagePreviewAndReply() throws Exception {
        getAdmin("?status=SENT")
                .andExpect(status().isOk())
                // 최근 것이 먼저
                .andExpect(jsonPath("$.items[0].id").value(sent))
                .andExpect(jsonPath("$.items[0].status").value("SENT"))
                .andExpect(jsonPath("$.items[0].memberEmail").value(AdminEmailMask.mask(fan.getEmail())))
                .andExpect(jsonPath("$.items[0].characterName").value(firstCharacterName))
                .andExpect(jsonPath("$.items[0].sentMessageId").value(sentMessage.getId()))
                // 실제 보낸 시각은 저장된 메시지의 시각이다
                .andExpect(jsonPath("$.items[0].sentAt").exists())
                // 메시지는 앞 100자만
                .andExpect(jsonPath("$.items[0].messagePreview").value(LONG_TEXT.substring(0, 100)))
                .andExpect(jsonPath("$.items[0].replied").value(true))
                .andExpect(jsonPath(byId(plannedSoon), hasSize(0)));
    }

    @Test
    void skippedAndCanceled_areFilteredByStatus() throws Exception {
        getAdmin("?status=SKIPPED")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].id").value(skipped))
                .andExpect(jsonPath(byId(canceled), hasSize(0)));
        getAdmin("?status=CANCELED")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].id").value(canceled))
                .andExpect(jsonPath(byId(skipped), hasSize(0)));
    }

    @Test
    void paging_splitsByPageAndCountsAll() throws Exception {
        Integer plannedTotal = jdbcTemplate.queryForObject(
                "SELECT count(*) FROM proactive_plans WHERE status = 'PLANNED'", Integer.class);

        getAdmin("?size=1")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items", hasSize(1)))
                .andExpect(jsonPath("$.items[0].id").value(plannedSoon))
                .andExpect(jsonPath("$.totalElements").value(plannedTotal));
        getAdmin("?size=1&page=1")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.page").value(1))
                .andExpect(jsonPath("$.items[0].id").value(plannedLater));
    }

    @Test
    void invalidPageOrStatus_returns_400() throws Exception {
        getAdmin("?page=-1").andExpect(status().isBadRequest());
        getAdmin("?size=0").andExpect(status().isBadRequest());
        getAdmin("?size=101").andExpect(status().isBadRequest());
        getAdmin("?status=NOPE").andExpect(status().isBadRequest());
    }

    @Test
    void memberToken_returns_403() throws Exception {
        String memberToken = jwtProvider.createAccessToken(fan.getId(), "MEMBER");

        mockMvc.perform(get("/admin/proactive-plans").header(HttpHeaders.AUTHORIZATION, "Bearer " + memberToken))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("ADMIN_REQUIRED"));
    }

    @Test
    void withoutToken_returns_401() throws Exception {
        mockMvc.perform(get("/admin/proactive-plans"))
                .andExpect(status().isUnauthorized());
    }
}
