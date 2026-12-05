package com.peachfive.peachtalk.character;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.peachfive.peachtalk.chat.entity.Conversation;
import com.peachfive.peachtalk.chat.entity.Message;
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
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.annotation.Transactional;

// 숨긴 캐릭터의 앱 API 동작 (S15P31C109-404)
// - 캐릭터 목록·상세에서 빠진다 (상세 404)
// - 새 대화방 열기·메시지 보내기·BGM은 409 CHARACTER_HIDDEN
// - 이미 있는 대화방 열기와 메시지 읽기는 그대로 된다 (읽기 전용)
// 캐릭터는 테스트 전용으로 하나 넣어 숨긴다 (시드 캐릭터를 건드리지 않는다)
// @Transactional: 테스트마다 끝나면 DB는 롤백된다
@SpringBootTest
@AutoConfigureMockMvc
@Transactional
class CharacterHiddenAppApiTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private MemberRepository memberRepository;
    @Autowired private SubscriptionRepository subscriptionRepository;
    @Autowired private ConversationRepository conversationRepository;
    @Autowired private MessageRepository messageRepository;
    @Autowired private JdbcTemplate jdbcTemplate;
    @Autowired private JwtProvider jwtProvider;
    @Autowired private EntityManager entityManager;

    private Member member;
    private Long characterId;

    @BeforeEach
    void setUp() {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        member = memberRepository.saveAndFlush(new Member("hidden-" + suffix + "@example.com",
                "hashed", "h" + suffix, LocalDate.of(2001, 3, 14), null));
        subscriptionRepository.saveAndFlush(Subscription.free(member.getId()));

        characterId = jdbcTemplate.queryForObject("""
                INSERT INTO characters (group_id, code, name, name_en, short_bio, bio, initial_message,
                                        theme_color, avatar_bg_color, persona_profile, persona_version,
                                        bgm_storage_key, hidden_at)
                VALUES ((SELECT id FROM character_groups ORDER BY id LIMIT 1), ?, '숨김', 'HIDDEN', '한 줄 소개',
                        '상세 소개', '안녕!', '#FF8FA3', '#FFE5EC', '페르소나', 1, NULL, now())
                RETURNING id
                """, Long.class, "hidden-" + suffix);
        entityManager.clear();
    }

    private MockHttpServletRequestBuilder as(MockHttpServletRequestBuilder request) {
        return request.header(HttpHeaders.AUTHORIZATION,
                "Bearer " + jwtProvider.createAccessToken(member.getId(), member.getRole().name()));
    }

    private ResultActions send(String text) throws Exception {
        return mockMvc.perform(as(post("/chats/{characterId}/messages", characterId))
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"text\": \"" + text + "\", \"clientMessageId\": \"" + UUID.randomUUID() + "\"}"));
    }

    private Long existingConversationWithMessage() {
        Long conversationId = conversationRepository.saveAndFlush(new Conversation(member.getId(), characterId)).getId();
        messageRepository.saveAndFlush(new Message(conversationId, MessageRole.ASSISTANT, "숨기기 전 대화"));
        return conversationId;
    }

    private int countConversations() {
        return jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM conversations WHERE member_id = ? AND character_id = ?",
                Integer.class, member.getId(), characterId);
    }

    // ===== 캐릭터 목록·상세 =====

    @Test
    void list_excludesHiddenCharacter() throws Exception {
        mockMvc.perform(as(get("/characters")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[?(@.id == '" + characterId + "')]").isEmpty());
    }

    @Test
    void afterUnhide_characterIsBackInListAndDetail() throws Exception {
        jdbcTemplate.update("UPDATE characters SET hidden_at = NULL WHERE id = ?", characterId);
        entityManager.clear();

        mockMvc.perform(as(get("/characters")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[?(@.id == '" + characterId + "')].name").value("숨김"));
        mockMvc.perform(as(get("/characters/{characterId}", characterId)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.name").value("숨김"));
    }

    @Test
    void detail_hiddenCharacter_returns_404() throws Exception {
        mockMvc.perform(as(get("/characters/{characterId}", characterId)))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("NOT_FOUND"));
    }

    // ===== 대화방 열기 =====

    @Test
    void open_withoutConversation_returns_409_andCreatesNothing() throws Exception {
        mockMvc.perform(as(post("/chats/{characterId}", characterId)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("CHARACTER_HIDDEN"));

        assertThat(countConversations()).isZero();
    }

    @Test
    void open_existingConversation_isAllowed_readOnly() throws Exception {
        existingConversationWithMessage();

        mockMvc.perform(as(post("/chats/{characterId}", characterId)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.characterId").value(String.valueOf(characterId)))
                .andExpect(jsonPath("$.lastMessage.text").value("숨기기 전 대화"));

        assertThat(countConversations()).isEqualTo(1);
    }

    // ===== 메시지 =====

    @Test
    void send_returns_409_andSavesNothing() throws Exception {
        Long conversationId = existingConversationWithMessage();

        send("안녕").andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("CHARACTER_HIDDEN"));

        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM messages WHERE conversation_id = ?", Integer.class, conversationId)).isEqualTo(1);
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM usage_charges WHERE member_id = ?", Integer.class, member.getId())).isZero();
    }

    @Test
    void send_withoutConversation_returns_409_andCreatesNothing() throws Exception {
        send("안녕").andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("CHARACTER_HIDDEN"));

        assertThat(countConversations()).isZero();
    }

    @Test
    void history_ofExistingConversation_isStillReadable() throws Exception {
        existingConversationWithMessage();

        mockMvc.perform(as(get("/chats/{characterId}/messages", characterId)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].text").value("숨기기 전 대화"));
    }

    // ===== 대화 목록의 캐릭터 표시 정보 =====

    @Test
    void chatList_includesHiddenCharacterNamePhotoAndFlag() throws Exception {
        existingConversationWithMessage();
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        // 갤러리 2장 중 sort_order가 앞선 사진이 대표 사진. 배경은 대표 사진이 되지 않는다
        jdbcTemplate.update("INSERT INTO character_images (character_id, image_type, image_key, sort_order) VALUES "
                        + "(?, 'BACKGROUND', ?, 0), (?, 'GALLERY', ?, 1), (?, 'GALLERY', ?, 0)",
                characterId, "characters/" + characterId + "/background/bg-" + suffix + ".png",
                characterId, "characters/" + characterId + "/gallery/second-" + suffix + ".png",
                characterId, "characters/" + characterId + "/gallery/first-" + suffix + ".png");

        String mine = "$[?(@.characterId == '" + characterId + "')]";
        mockMvc.perform(as(get("/chats")))
                .andExpect(status().isOk())
                .andExpect(jsonPath(mine + ".characterName").value("숨김"))
                .andExpect(jsonPath(mine + ".characterHidden").value(true))
                .andExpect(jsonPath(mine + ".characterProfileImageUrl").value(
                        org.hamcrest.Matchers.contains(org.hamcrest.Matchers.endsWith("/first-" + suffix + ".png"))));
    }

    @Test
    void openExisting_returnsHiddenFlag_withoutPhoto() throws Exception {
        existingConversationWithMessage();

        mockMvc.perform(as(post("/chats/{characterId}", characterId)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.characterName").value("숨김"))
                .andExpect(jsonPath("$.characterHidden").value(true))
                .andExpect(jsonPath("$.characterProfileImageUrl").isEmpty());
    }

    @Test
    void chatList_visibleCharacter_isNotHidden() throws Exception {
        existingConversationWithMessage();
        jdbcTemplate.update("UPDATE characters SET hidden_at = NULL WHERE id = ?", characterId);
        entityManager.clear();

        mockMvc.perform(as(get("/chats")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[?(@.characterId == '" + characterId + "')].characterHidden").value(false));
    }

    // ===== BGM =====

    @Test
    void bgm_returns_409() throws Exception {
        mockMvc.perform(as(get("/characters/{characterId}/bgm", characterId)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("CHARACTER_HIDDEN"));
    }
}
