package com.peachfive.peachtalk.admin;

import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.nullValue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import com.peachfive.peachtalk.common.security.JwtProvider;
import com.peachfive.peachtalk.subscription.entity.Subscription;
import com.peachfive.peachtalk.subscription.repository.SubscriptionRepository;
import com.peachfive.peachtalk.user.entity.Member;
import com.peachfive.peachtalk.user.repository.MemberRepository;
import jakarta.persistence.EntityManager;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.annotation.Transactional;

// 관리자 캐릭터 이벤트 메시지 등록·수정·취소·목록 API (S15P31C109-418)를 실제 앱 설정·로컬 DB로 확인한다
// 캐릭터는 테스트마다 새로 만들어 다른 이벤트와 섞이지 않게 한다
// @Transactional: 테스트마다 끝나면 DB는 롤백된다
@SpringBootTest
@AutoConfigureMockMvc
@Transactional
class AdminCharacterEventApiTest {

    private static final ZoneOffset KST = ZoneOffset.ofHours(9);

    @Autowired private MockMvc mockMvc;
    @Autowired private MemberRepository memberRepository;
    @Autowired private SubscriptionRepository subscriptionRepository;
    @Autowired private JdbcTemplate jdbcTemplate;
    @Autowired private JwtProvider jwtProvider;
    @Autowired private EntityManager entityManager;

    private Member member;
    private String adminToken;
    private String memberToken;
    private Long characterId;

    @BeforeEach
    void setUp() {
        Member admin = createMember("admin");
        jdbcTemplate.update("UPDATE members SET role = 'ADMIN' WHERE id = ?", admin.getId());
        member = createMember("member");
        adminToken = jwtProvider.createAccessToken(admin.getId(), "ADMIN");
        memberToken = jwtProvider.createAccessToken(member.getId(), "MEMBER");
        characterId = newCharacter();
        // SQL로 바꾼 역할을 JPA가 다시 읽게 한다 (관리자 확인은 요청마다 DB의 역할을 본다)
        entityManager.clear();
    }

    // ===== 권한 =====

    @Test
    void 관리자가_아니면_403() throws Exception {
        mockMvc.perform(get("/admin/characters/{id}/events", characterId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + memberToken))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("ADMIN_REQUIRED"));
    }

    // ===== 등록·목록 =====

    @Test
    void 등록하면_보낼_예정으로_저장되고_목록은_보낼_시각_최신순() throws Exception {
        OffsetDateTime later = future(48);
        create(eventBody("늦은 공지", "안녕 {닉네임}!", "https://example.com/mv", "MV 보기", future(24)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.characterId").value(characterId))
                .andExpect(jsonPath("$.title").value("늦은 공지"))
                .andExpect(jsonPath("$.body").value("안녕 {닉네임}!"))
                .andExpect(jsonPath("$.linkUrl").value("https://example.com/mv"))
                .andExpect(jsonPath("$.linkLabel").value("MV 보기"))
                .andExpect(jsonPath("$.status").value("SCHEDULED"))
                .andExpect(jsonPath("$.delivery.total").value(0));
        create(eventBody("발매 공지", "곧 만나요", null, null, later)).andExpect(status().isCreated())
                .andExpect(jsonPath("$.linkUrl").value(nullValue()));

        list().andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(2)))
                .andExpect(jsonPath("$[0].title").value("발매 공지"))
                .andExpect(jsonPath("$[1].title").value("늦은 공지"));
    }

    @Test
    void 빈_문자열_링크는_링크_없음으로_저장() throws Exception {
        create(eventBody("공지", "본문", "", "", future(1))).andExpect(status().isCreated())
                .andExpect(jsonPath("$.linkUrl").value(nullValue()))
                .andExpect(jsonPath("$.linkLabel").value(nullValue()));
    }

    @Test
    void 입력값이_잘못되면_400() throws Exception {
        create(eventBody(" ", "본문", null, null, future(1))).andExpect(status().isBadRequest());
        create(eventBody("공지", "가".repeat(1001), null, null, future(1))).andExpect(status().isBadRequest());
        create(eventBody("공지", "본문", "https://example.com", null, future(1)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("링크 주소와 버튼 문구는 함께 입력해 주세요."));
        create(eventBody("공지", "본문", "http://example.com", "보기", future(1)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("링크 주소는 https://로 시작하는 주소를 입력해 주세요."));
        create(eventBody("공지", "본문", "https://", "보기", future(1))).andExpect(status().isBadRequest());
        create(eventBody("공지", "본문", null, null, OffsetDateTime.now(KST).minusMinutes(1)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("보낼 시각은 지금 이후로 입력해 주세요."));
        create("""
                {"title": "공지", "body": "본문"}
                """).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));

        list().andExpect(jsonPath("$", hasSize(0)));
    }

    @Test
    void 숨긴_캐릭터는_등록_409_없는_캐릭터는_404() throws Exception {
        jdbcTemplate.update("UPDATE characters SET hidden_at = now() WHERE id = ?", characterId);
        create(eventBody("공지", "본문", null, null, future(1)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("CHARACTER_HIDDEN"));

        mockMvc.perform(post("/admin/characters/{id}/events", Long.MAX_VALUE)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(eventBody("공지", "본문", null, null, future(1))))
                .andExpect(status().isNotFound());
    }

    // ===== 수정 =====

    @Test
    void 보낸_값만_고치고_빈_문자열이면_링크를_지운다() throws Exception {
        Long eventId = created(eventBody("공지", "본문", "https://example.com", "보기", future(5)));

        update(eventId, """
                {"title": "새 제목"}
                """).andExpect(status().isOk())
                .andExpect(jsonPath("$.title").value("새 제목"))
                .andExpect(jsonPath("$.body").value("본문"))
                .andExpect(jsonPath("$.linkUrl").value("https://example.com"));

        update(eventId, """
                {"linkUrl": "", "linkLabel": ""}
                """).andExpect(status().isOk())
                .andExpect(jsonPath("$.linkUrl").value(nullValue()))
                .andExpect(jsonPath("$.linkLabel").value(nullValue()));
    }

    @Test
    void 수정_후_링크_짝이_안_맞거나_지난_시각이면_400() throws Exception {
        Long eventId = created(eventBody("공지", "본문", "https://example.com", "보기", future(5)));

        update(eventId, """
                {"linkLabel": ""}
                """).andExpect(status().isBadRequest());
        update(eventId, """
                {"body": "  "}
                """).andExpect(status().isBadRequest());
        update(eventId, """
                {"sendAt": "%s"}
                """.formatted(OffsetDateTime.now(KST).minusHours(1))).andExpect(status().isBadRequest());
    }

    @Test
    void 숨긴_캐릭터의_이벤트는_수정_409_취소는_된다() throws Exception {
        Long eventId = created(eventBody("공지", "본문", null, null, future(5)));
        jdbcTemplate.update("UPDATE characters SET hidden_at = now() WHERE id = ?", characterId);
        entityManager.clear();

        update(eventId, """
                {"title": "새 제목"}
                """).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("CHARACTER_HIDDEN"));
        cancel(eventId).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("CANCELED"));
    }

    // ===== 취소·상태 =====

    @Test
    void 취소하면_다시_취소하거나_고칠_수_없다() throws Exception {
        Long eventId = created(eventBody("공지", "본문", null, null, future(5)));

        cancel(eventId).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("CANCELED"));
        cancel(eventId).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("CHARACTER_EVENT_NOT_CHANGEABLE"));
        update(eventId, """
                {"title": "새 제목"}
                """).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("CHARACTER_EVENT_NOT_CHANGEABLE"));
    }

    @Test
    void 보내기_시작한_이벤트는_수정_취소_409() throws Exception {
        Long eventId = created(eventBody("공지", "본문", null, null, future(5)));
        jdbcTemplate.update("UPDATE character_events SET status = 'SENDING' WHERE id = ?", eventId);
        entityManager.clear();

        update(eventId, """
                {"title": "새 제목"}
                """).andExpect(status().isConflict());
        cancel(eventId).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("CHARACTER_EVENT_NOT_CHANGEABLE"));
    }

    @Test
    void 없는_이벤트는_404() throws Exception {
        update(Long.MAX_VALUE, "{}").andExpect(status().isNotFound());
        cancel(Long.MAX_VALUE).andExpect(status().isNotFound());
    }

    // ===== 발송 결과 =====

    @Test
    void 목록에_상태별_발송_수가_나온다() throws Exception {
        Long eventId = created(eventBody("공지", "본문", null, null, future(5)));
        jdbcTemplate.update("UPDATE character_events SET status = 'SENDING' WHERE id = ?", eventId);

        // 회원 세 명: 보냄 1 · 대기 1 · 실패 1
        Member sentMember = createMember("sent");
        Long sentConversation = conversation(sentMember.getId());
        Long messageId = jdbcTemplate.queryForObject("""
                INSERT INTO messages (conversation_id, role, text, character_event_id)
                VALUES (?, 'ASSISTANT', '본문', ?) RETURNING id
                """, Long.class, sentConversation, eventId);
        delivery(eventId, sentMember.getId(), sentConversation, "SENT", messageId);
        delivery(eventId, member.getId(), conversation(member.getId()), "PENDING", null);
        Member failedMember = createMember("failed");
        delivery(eventId, failedMember.getId(), conversation(failedMember.getId()), "FAILED", null);
        entityManager.clear(); // SQL로 바꾼 상태(SENDING)를 JPA가 다시 읽게 한다

        list().andExpect(status().isOk())
                .andExpect(jsonPath("$[0].status").value("SENDING"))
                .andExpect(jsonPath("$[0].delivery.total").value(3))
                .andExpect(jsonPath("$[0].delivery.sent").value(1))
                .andExpect(jsonPath("$[0].delivery.pending").value(1))
                .andExpect(jsonPath("$[0].delivery.failed").value(1));
    }

    // ===== 도우미 =====

    private Member createMember(String prefix) {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        Member created = memberRepository.saveAndFlush(new Member(prefix + "-" + suffix + "@example.com",
                "hashed", prefix.charAt(0) + suffix, LocalDate.of(2001, 3, 14), null));
        subscriptionRepository.saveAndFlush(Subscription.free(created.getId()));
        return created;
    }

    private Long newCharacter() {
        String code = "event-" + UUID.randomUUID().toString().substring(0, 8);
        return jdbcTemplate.queryForObject("""
                INSERT INTO characters (group_id, code, name, name_en, short_bio, bio, initial_message,
                                        theme_color, avatar_bg_color, persona_profile, persona_version)
                VALUES ((SELECT id FROM character_groups ORDER BY id LIMIT 1), ?, '이벤트', 'EVENT', '한 줄 소개',
                        '상세 소개', '안녕!', '#FF8FA3', '#FFE5EC', '이름: 이벤트', 1)
                RETURNING id
                """, Long.class, code);
    }

    private Long conversation(Long memberId) {
        return jdbcTemplate.queryForObject(
                "INSERT INTO conversations (member_id, character_id) VALUES (?, ?) RETURNING id",
                Long.class, memberId, characterId);
    }

    private void delivery(Long eventId, Long memberId, Long conversationId, String status, Long messageId) {
        jdbcTemplate.update("""
                INSERT INTO character_event_deliveries (event_id, member_id, conversation_id, status, message_id)
                VALUES (?, ?, ?, ?, ?)
                """, eventId, memberId, conversationId, status, messageId);
    }

    private static OffsetDateTime future(int hours) {
        return OffsetDateTime.now(KST).plusHours(hours).withNano(0);
    }

    private static String eventBody(String title, String body, String linkUrl, String linkLabel,
                                    OffsetDateTime sendAt) {
        return """
                {"title": %s, "body": %s, "linkUrl": %s, "linkLabel": %s, "sendAt": "%s"}
                """.formatted(json(title), json(body), json(linkUrl), json(linkLabel), sendAt);
    }

    private static String json(String value) {
        return value == null ? "null" : "\"" + value + "\"";
    }

    private ResultActions create(String body) throws Exception {
        return mockMvc.perform(post("/admin/characters/{id}/events", characterId)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content(body));
    }

    private Long created(String body) throws Exception {
        String response = create(body).andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        return ((Number) JsonPath.read(response, "$.id")).longValue();
    }

    private ResultActions list() throws Exception {
        return mockMvc.perform(get("/admin/characters/{id}/events", characterId)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken));
    }

    private ResultActions update(Long eventId, String body) throws Exception {
        return mockMvc.perform(patch("/admin/events/{id}", eventId)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content(body));
    }

    private ResultActions cancel(Long eventId) throws Exception {
        return mockMvc.perform(post("/admin/events/{id}/cancel", eventId)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken));
    }
}
