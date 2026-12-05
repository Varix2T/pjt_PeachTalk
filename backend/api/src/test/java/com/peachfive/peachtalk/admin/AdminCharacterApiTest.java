package com.peachfive.peachtalk.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.everyItem;
import static org.hamcrest.Matchers.notNullValue;
import static org.hamcrest.Matchers.nullValue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.peachfive.peachtalk.common.security.JwtProvider;
import com.peachfive.peachtalk.subscription.entity.Subscription;
import com.peachfive.peachtalk.subscription.repository.SubscriptionRepository;
import com.peachfive.peachtalk.user.entity.Member;
import com.peachfive.peachtalk.user.repository.MemberRepository;
import jakarta.persistence.EntityManager;
import java.time.LocalDate;
import java.util.Map;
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

// 관리자 캐릭터 API (S15P31C109-339)를 실제 앱 설정·로컬 DB로 확인한다
// GET /api/admin/characters, GET·PATCH /api/admin/characters/{id}
// 캐릭터는 테스트 전용으로 하나 넣어 쓴다 (시드 캐릭터 값에 기대지 않는다)
// @Transactional: 테스트마다 끝나면 DB는 롤백된다
@SpringBootTest
@AutoConfigureMockMvc
@Transactional
class AdminCharacterApiTest {

    private static final String PERSONA = "밝고 수다스러운 테스트 캐릭터.\n말끝에 물결표를 자주 쓴다.";

    @Autowired private MockMvc mockMvc;
    @Autowired private MemberRepository memberRepository;
    @Autowired private SubscriptionRepository subscriptionRepository;
    @Autowired private JdbcTemplate jdbcTemplate;
    @Autowired private JwtProvider jwtProvider;
    @Autowired private EntityManager entityManager;

    private String adminToken;
    private String memberToken;
    private Long characterId;

    @BeforeEach
    void setUp() {
        Member admin = createMember("admin");
        jdbcTemplate.update("UPDATE members SET role = 'ADMIN' WHERE id = ?", admin.getId());
        Member member = createMember("member");
        adminToken = jwtProvider.createAccessToken(admin.getId(), "ADMIN");
        memberToken = jwtProvider.createAccessToken(member.getId(), "MEMBER");

        String code = "test-" + UUID.randomUUID().toString().substring(0, 8);
        characterId = jdbcTemplate.queryForObject("""
                INSERT INTO characters (group_id, code, name, name_en, short_bio, bio, initial_message,
                                        channel_preview_text, theme_color, avatar_bg_color, persona_profile,
                                        persona_version, voice_id, proactive_min_hours, proactive_max_hours)
                VALUES ((SELECT id FROM character_groups ORDER BY id LIMIT 1), ?, '테스트', 'TEST', '한 줄 소개',
                        '상세 소개', '안녕!', '말풍선', '#FF8FA3', '#FFE5EC', ?, 3, 'test_voice', 2, 6)
                RETURNING id
                """, Long.class, code, PERSONA);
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

    private ResultActions patchCharacter(String json) throws Exception {
        return mockMvc.perform(patch("/admin/characters/" + characterId)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content(json));
    }

    // 수정 뒤 DB에 실제로 들어간 값. JPA가 기억해 둔 값이 아니라 DB를 직접 읽는다
    private Map<String, Object> row() {
        entityManager.flush();
        return jdbcTemplate.queryForMap("SELECT * FROM characters WHERE id = ?", characterId);
    }

    // ===== 조회 =====

    @Test
    void list_returnsCharactersWithoutPersonaText() throws Exception {
        String mine = "$[?(@.id == " + characterId + ")]";
        getAs(adminToken, "/admin/characters")
                .andExpect(status().isOk())
                .andExpect(jsonPath(mine + ".name").value("테스트"))
                .andExpect(jsonPath(mine + ".voiceId").value("test_voice"))
                .andExpect(jsonPath(mine + ".personaVersion").value(3))
                .andExpect(jsonPath(mine + ".proactiveMinHours").value(2))
                .andExpect(jsonPath(mine + ".proactiveMaxHours").value(6))
                // 목록에는 긴 페르소나 본문을 넣지 않는다
                .andExpect(jsonPath(mine + ".personaProfile").doesNotExist());
    }

    @Test
    void detail_returnsAllEditableFieldsIncludingPersona() throws Exception {
        getAs(adminToken, "/admin/characters/" + characterId)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(characterId))
                .andExpect(jsonPath("$.name").value("테스트"))
                .andExpect(jsonPath("$.nameEn").value("TEST"))
                .andExpect(jsonPath("$.shortBio").value("한 줄 소개"))
                .andExpect(jsonPath("$.bio").value("상세 소개"))
                .andExpect(jsonPath("$.initialMessage").value("안녕!"))
                .andExpect(jsonPath("$.channelPreviewText").value("말풍선"))
                .andExpect(jsonPath("$.themeColor").value("#FF8FA3"))
                .andExpect(jsonPath("$.avatarBgColor").value("#FFE5EC"))
                .andExpect(jsonPath("$.personaProfile").value(PERSONA))
                .andExpect(jsonPath("$.personaVersion").value(3))
                .andExpect(jsonPath("$.voiceId").value("test_voice"))
                .andExpect(jsonPath("$.proactiveMinHours").value(2))
                .andExpect(jsonPath("$.proactiveMaxHours").value(6));
    }

    @Test
    void detail_unknownId_returns_404() throws Exception {
        getAs(adminToken, "/admin/characters/999999999")
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("NOT_FOUND"));
    }

    // ===== 수정 =====

    @Test
    void patch_changesOnlySentFields_andKeepsPersonaVersion() throws Exception {
        patchCharacter("""
                {"name": "새 이름", "shortBio": "새 소개", "proactiveMinHours": 3, "proactiveMaxHours": 12}
                """)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.name").value("새 이름"))
                .andExpect(jsonPath("$.personaVersion").value(3));

        Map<String, Object> row = row();
        assertThat(row.get("name")).isEqualTo("새 이름");
        assertThat(row.get("short_bio")).isEqualTo("새 소개");
        assertThat(row.get("proactive_min_hours")).isEqualTo(3);
        assertThat(row.get("proactive_max_hours")).isEqualTo(12);
        // 보내지 않은 값은 그대로
        assertThat(row.get("name_en")).isEqualTo("TEST");
        assertThat(row.get("persona_profile")).isEqualTo(PERSONA);
        assertThat(row.get("persona_version")).isEqualTo(3);
        assertThat(row.get("voice_id")).isEqualTo("test_voice");
    }

    @Test
    void patch_personaChanged_incrementsPersonaVersion() throws Exception {
        patchCharacter("""
                {"personaProfile": "차분하고 말수가 적은 캐릭터."}
                """)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.personaProfile").value("차분하고 말수가 적은 캐릭터."))
                .andExpect(jsonPath("$.personaVersion").value(4));

        assertThat(row().get("persona_version")).isEqualTo(4);
    }

    @Test
    void patch_samePersona_keepsPersonaVersion() throws Exception {
        // 수정 화면은 폼 전체를 보내므로, 페르소나를 건드리지 않아도 같은 본문이 온다
        String body = "{\"name\": \"새 이름\", \"personaProfile\": \"" + PERSONA.replace("\n", "\\n") + "\"}";
        patchCharacter(body)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.personaVersion").value(3));

        assertThat(row().get("persona_version")).isEqualTo(3);
    }

    @Test
    void patch_emptyString_clearsOptionalFields() throws Exception {
        patchCharacter("""
                {"voiceId": "", "channelPreviewText": "  "}
                """)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.voiceId").isEmpty())
                .andExpect(jsonPath("$.channelPreviewText").isEmpty());

        Map<String, Object> row = row();
        assertThat(row.get("voice_id")).isNull();
        assertThat(row.get("channel_preview_text")).isNull();
    }

    @Test
    void patch_isVisibleOnPublicCharacterApi_withoutPersona() throws Exception {
        patchCharacter("""
                {"name": "새 이름", "personaProfile": "새 페르소나"}
                """).andExpect(status().isOk());

        getAs(memberToken, "/characters/" + characterId)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.name").value("새 이름"))
                .andExpect(jsonPath("$.personaProfile").doesNotExist());
    }

    @Test
    void patch_updatesUpdatedAt() throws Exception {
        jdbcTemplate.update("UPDATE characters SET updated_at = now() - interval '1 day' WHERE id = ?", characterId);
        entityManager.clear();

        patchCharacter("""
                {"name": "새 이름"}
                """).andExpect(status().isOk());

        entityManager.flush();
        assertThat(jdbcTemplate.queryForObject(
                "SELECT updated_at > now() - interval '1 hour' FROM characters WHERE id = ?", Boolean.class, characterId))
                .isTrue();
    }

    // ===== 검증 실패 (400) =====

    @Test
    void patch_minGreaterThanMax_returns_400() throws Exception {
        patchCharacter("""
                {"proactiveMinHours": 8, "proactiveMaxHours": 4}
                """)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));

        assertThat(row().get("proactive_min_hours")).isEqualTo(2);
    }

    @Test
    void patch_onlyMinAboveStoredMax_returns_400() throws Exception {
        // 최대(6)는 보내지 않고 최소만 10으로 올리면 저장된 최대보다 커진다
        patchCharacter("""
                {"proactiveMinHours": 10}
                """)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
    }

    @Test
    void patch_zeroHours_returns_400() throws Exception {
        patchCharacter("""
                {"proactiveMinHours": 0}
                """)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
    }

    @Test
    void patch_blankRequiredField_returns_400() throws Exception {
        patchCharacter("""
                {"name": "   "}
                """)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));

        patchCharacter("""
                {"personaProfile": ""}
                """)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));

        assertThat(row().get("name")).isEqualTo("테스트");
    }

    @Test
    void patch_invalidColor_returns_400() throws Exception {
        patchCharacter("""
                {"themeColor": "pink"}
                """)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
    }

    @Test
    void patch_tooLongName_returns_400() throws Exception {
        patchCharacter("{\"name\": \"" + "가".repeat(101) + "\"}")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
    }

    @Test
    void patch_unknownId_returns_404() throws Exception {
        mockMvc.perform(patch("/admin/characters/999999999")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\": \"새 이름\"}"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("NOT_FOUND"));
    }

    // ===== 숨김·숨김 해제 (S15P31C109-404) =====

    private ResultActions postAs(String token, String path) throws Exception {
        return mockMvc.perform(post(path).header(HttpHeaders.AUTHORIZATION, "Bearer " + token));
    }

    @Test
    void hide_setsHiddenAt_andKeepsData() throws Exception {
        postAs(adminToken, "/admin/characters/" + characterId + "/hide")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(characterId))
                .andExpect(jsonPath("$.hiddenAt").isNotEmpty())
                .andExpect(jsonPath("$.name").value("테스트"));

        Map<String, Object> row = row();
        assertThat(row.get("hidden_at")).isNotNull();
        // 데이터는 지우지 않는다
        assertThat(row.get("name")).isEqualTo("테스트");
        assertThat(row.get("persona_profile")).isEqualTo(PERSONA);
    }

    @Test
    void hide_alreadyHidden_returns_409() throws Exception {
        postAs(adminToken, "/admin/characters/" + characterId + "/hide").andExpect(status().isOk());

        postAs(adminToken, "/admin/characters/" + characterId + "/hide")
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("CHARACTER_ALREADY_HIDDEN"));
    }

    @Test
    void unhide_clearsHiddenAt() throws Exception {
        postAs(adminToken, "/admin/characters/" + characterId + "/hide").andExpect(status().isOk());

        postAs(adminToken, "/admin/characters/" + characterId + "/unhide")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.hiddenAt").isEmpty());

        assertThat(row().get("hidden_at")).isNull();
    }

    @Test
    void unhide_notHidden_returns_409() throws Exception {
        postAs(adminToken, "/admin/characters/" + characterId + "/unhide")
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("CHARACTER_NOT_HIDDEN"));
    }

    @Test
    void hideAndUnhide_unknownId_returns_404() throws Exception {
        postAs(adminToken, "/admin/characters/999999999/hide")
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("NOT_FOUND"));
        postAs(adminToken, "/admin/characters/999999999/unhide")
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("NOT_FOUND"));
    }

    @Test
    void list_filtersByVisibility() throws Exception {
        String mine = "$[?(@.id == " + characterId + ")]";
        // 기본(VISIBLE): 공개 캐릭터만
        getAs(adminToken, "/admin/characters")
                .andExpect(status().isOk())
                .andExpect(jsonPath(mine + ".name").value("테스트"))
                .andExpect(jsonPath("$[*].hiddenAt", everyItem(nullValue())));

        postAs(adminToken, "/admin/characters/" + characterId + "/hide").andExpect(status().isOk());

        getAs(adminToken, "/admin/characters")
                .andExpect(status().isOk())
                .andExpect(jsonPath(mine).isEmpty());
        getAs(adminToken, "/admin/characters?visibility=VISIBLE")
                .andExpect(jsonPath(mine).isEmpty());
        getAs(adminToken, "/admin/characters?visibility=HIDDEN")
                .andExpect(status().isOk())
                .andExpect(jsonPath(mine + ".hiddenAt").isNotEmpty())
                .andExpect(jsonPath("$[*].hiddenAt", everyItem(notNullValue())));
        getAs(adminToken, "/admin/characters?visibility=ALL")
                .andExpect(status().isOk())
                .andExpect(jsonPath(mine + ".name").value("테스트"));
    }

    @Test
    void list_unknownVisibility_returns_400() throws Exception {
        getAs(adminToken, "/admin/characters?visibility=DELETED")
                .andExpect(status().isBadRequest());
    }

    @Test
    void hiddenCharacter_canStillBeEdited() throws Exception {
        postAs(adminToken, "/admin/characters/" + characterId + "/hide").andExpect(status().isOk());

        patchCharacter("""
                {"name": "숨긴 뒤 수정"}
                """)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.name").value("숨긴 뒤 수정"))
                .andExpect(jsonPath("$.hiddenAt").isNotEmpty());
    }

    // ===== 권한 =====

    @Test
    void memberToken_returns_403_onHideAndUnhide() throws Exception {
        postAs(memberToken, "/admin/characters/" + characterId + "/hide")
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("ADMIN_REQUIRED"));
        postAs(memberToken, "/admin/characters/" + characterId + "/unhide")
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("ADMIN_REQUIRED"));

        assertThat(row().get("hidden_at")).isNull();
    }

    @Test
    void memberToken_returns_403_onEveryAdminCharacterApi() throws Exception {
        getAs(memberToken, "/admin/characters")
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("ADMIN_REQUIRED"));
        getAs(memberToken, "/admin/characters/" + characterId)
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("ADMIN_REQUIRED"));
        mockMvc.perform(patch("/admin/characters/" + characterId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + memberToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\": \"탈취\"}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("ADMIN_REQUIRED"));

        assertThat(row().get("name")).isEqualTo("테스트");
    }

    @Test
    void withoutToken_returns_401() throws Exception {
        mockMvc.perform(get("/admin/characters"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("UNAUTHORIZED"));
    }
}
