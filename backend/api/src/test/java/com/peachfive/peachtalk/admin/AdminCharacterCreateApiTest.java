package com.peachfive.peachtalk.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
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

// 관리자 캐릭터 신규 등록 API (S15P31C109-357)를 실제 앱 설정·로컬 DB로 확인한다
// GET·POST /api/admin/character-groups, POST /api/admin/characters
// 코드는 테스트마다 새로 만들어 기존 캐릭터·그룹과 겹치지 않게 한다
// @Transactional: 테스트마다 끝나면 DB는 롤백된다
@SpringBootTest
@AutoConfigureMockMvc
@Transactional
class AdminCharacterCreateApiTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private MemberRepository memberRepository;
    @Autowired private SubscriptionRepository subscriptionRepository;
    @Autowired private JdbcTemplate jdbcTemplate;
    @Autowired private JwtProvider jwtProvider;
    @Autowired private EntityManager entityManager;

    private String adminToken;
    private String memberToken;
    private String tag;            // 이번 테스트의 코드에 붙는 8글자
    private Long existingGroupId;  // 처음부터 있던 그룹 (피치걸스)

    @BeforeEach
    void setUp() {
        tag = UUID.randomUUID().toString().substring(0, 8);
        Member admin = createMember("admin");
        jdbcTemplate.update("UPDATE members SET role = 'ADMIN' WHERE id = ?", admin.getId());
        adminToken = jwtProvider.createAccessToken(admin.getId(), "ADMIN");
        Member member = createMember("member");
        memberToken = jwtProvider.createAccessToken(member.getId(), "MEMBER");
        existingGroupId = jdbcTemplate.queryForObject("SELECT id FROM character_groups ORDER BY id LIMIT 1", Long.class);
        entityManager.clear();
    }

    private Member createMember(String prefix) {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        Member created = memberRepository.saveAndFlush(new Member(prefix + "-" + suffix + "@example.com",
                "hashed", prefix.charAt(0) + suffix, LocalDate.of(2001, 3, 14), null));
        subscriptionRepository.saveAndFlush(Subscription.free(created.getId()));
        return created;
    }

    private ResultActions postAs(String token, String path, String json) throws Exception {
        return mockMvc.perform(post(path)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON)
                .content(json));
    }

    private ResultActions getAs(String token, String path) throws Exception {
        return mockMvc.perform(get(path).header(HttpHeaders.AUTHORIZATION, "Bearer " + token));
    }

    // 필수 값만 채운 캐릭터 등록 요청. 바꾸고 싶은 칸은 extra로 덮어쓴다 (예: "\"themeColor\": \"pink\"")
    private String characterJson(Long groupId, String code, String... extra) {
        StringBuilder json = new StringBuilder("""
                {"groupId": %d, "code": "%s", "name": "루미", "nameEn": "LUMI", "shortBio": "별을 좋아하는 루미예요.",
                 "bio": "다른 세계에서 온 가수.", "initialMessage": "안녕, 나는 루미야!",
                 "themeColor": "#7A5CFF", "avatarBgColor": "#EFEAFF",
                 "personaProfile": "이름: 루미\\n말투: 차분하고 다정하다."
                """.formatted(groupId, code).strip());
        for (String field : extra) {
            json.append(", ").append(field);
        }
        return json.append("}").toString();
    }

    private static Long idOf(ResultActions result) throws Exception {
        String body = result.andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        return JsonPath.parse(body).read("$.id", Number.class).longValue();
    }

    // ===== 그룹 =====

    @Test
    void groups_list_includesExistingGroup() throws Exception {
        getAs(adminToken, "/admin/character-groups")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[?(@.id == " + existingGroupId + ")].code").exists())
                .andExpect(jsonPath("$[?(@.id == " + existingGroupId + ")].name").exists());
    }

    @Test
    void groups_create_thenAppearsInList() throws Exception {
        ResultActions created = postAs(adminToken, "/admin/character-groups", """
                {"code": "starlight-%s", "name": "스타라이트", "context": "스타라이트는 우주를 여행하는 밴드다."}
                """.formatted(tag))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.code").value("starlight-" + tag))
                .andExpect(jsonPath("$.name").value("스타라이트"))
                .andExpect(jsonPath("$.context").value("스타라이트는 우주를 여행하는 밴드다."));
        Long groupId = idOf(created);

        getAs(adminToken, "/admin/character-groups")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[?(@.id == " + groupId + ")].name").value("스타라이트"));

        entityManager.flush();
        assertThat(jdbcTemplate.queryForObject(
                "SELECT context FROM character_groups WHERE id = ?", String.class, groupId))
                .isEqualTo("스타라이트는 우주를 여행하는 밴드다.");
    }

    @Test
    void groups_create_duplicateCode_returns_409() throws Exception {
        String body = """
                {"code": "dup-%s", "name": "그룹", "context": "배경"}
                """.formatted(tag);
        postAs(adminToken, "/admin/character-groups", body).andExpect(status().isCreated());
        postAs(adminToken, "/admin/character-groups", body)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("CODE_ALREADY_EXISTS"));
    }

    @Test
    void groups_create_invalidValues_return_400() throws Exception {
        // 코드는 영문 소문자·숫자·하이픈만
        postAs(adminToken, "/admin/character-groups", "{\"code\": \"Star Light\", \"name\": \"그룹\", \"context\": \"배경\"}")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
        postAs(adminToken, "/admin/character-groups", "{\"code\": \"ok-" + tag + "\", \"name\": \"  \", \"context\": \"배경\"}")
                .andExpect(status().isBadRequest());
        postAs(adminToken, "/admin/character-groups", "{\"code\": \"ok-" + tag + "\", \"name\": \"그룹\"}")
                .andExpect(status().isBadRequest());
    }

    // ===== 캐릭터 등록 =====

    @Test
    void create_withRequiredFieldsOnly_usesDefaults() throws Exception {
        String code = "lumi-" + tag;
        ResultActions created = postAs(adminToken, "/admin/characters", characterJson(existingGroupId, code))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.code").value(code))
                .andExpect(jsonPath("$.groupId").value(existingGroupId))
                .andExpect(jsonPath("$.name").value("루미"))
                .andExpect(jsonPath("$.nameEn").value("LUMI"))
                .andExpect(jsonPath("$.personaProfile").value("이름: 루미\n말투: 차분하고 다정하다."))
                // 새 캐릭터의 페르소나 버전은 1에서 시작한다
                .andExpect(jsonPath("$.personaVersion").value(1))
                // 보내지 않은 값: 선제발화 간격은 기본 2~6시간, 음성·말풍선·이미지는 없음
                .andExpect(jsonPath("$.proactiveMinHours").value(2))
                .andExpect(jsonPath("$.proactiveMaxHours").value(6))
                .andExpect(jsonPath("$.voiceId").isEmpty())
                .andExpect(jsonPath("$.channelPreviewText").isEmpty())
                .andExpect(jsonPath("$.profileImageUrl").isEmpty())
                .andExpect(jsonPath("$.createdAt").exists());
        Long characterId = idOf(created);

        entityManager.flush();
        Map<String, Object> row = jdbcTemplate.queryForMap("SELECT * FROM characters WHERE id = ?", characterId);
        assertThat(row.get("code")).isEqualTo(code);
        assertThat(row.get("group_id")).isEqualTo(existingGroupId);
        assertThat(row.get("persona_version")).isEqualTo(1);
        assertThat(row.get("voice_id")).isNull();
    }

    @Test
    void create_withAllFields_inNewGroup() throws Exception {
        Long groupId = idOf(postAs(adminToken, "/admin/character-groups", """
                {"code": "starlight-%s", "name": "스타라이트", "context": "우주를 여행하는 밴드."}
                """.formatted(tag)).andExpect(status().isCreated()));

        postAs(adminToken, "/admin/characters", characterJson(groupId, "lumi-" + tag,
                "\"channelPreviewText\": \"새 노래\\n들으러 와!\"", "\"voiceId\": \"lumi_voice\"",
                "\"proactiveMinHours\": 4", "\"proactiveMaxHours\": 12"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.groupId").value(groupId))
                .andExpect(jsonPath("$.groupName").value("스타라이트"))
                .andExpect(jsonPath("$.channelPreviewText").value("새 노래\n들으러 와!"))
                .andExpect(jsonPath("$.voiceId").value("lumi_voice"))
                .andExpect(jsonPath("$.proactiveMinHours").value(4))
                .andExpect(jsonPath("$.proactiveMaxHours").value(12));
    }

    @Test
    void created_isVisibleOnAdminListAndPublicApi_andChatCanOpen() throws Exception {
        Long characterId = idOf(postAs(adminToken, "/admin/characters",
                characterJson(existingGroupId, "lumi-" + tag)).andExpect(status().isCreated()));

        // 관리자 목록
        getAs(adminToken, "/admin/characters")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[?(@.id == " + characterId + ")].name").value("루미"));

        // 앱이 쓰는 공개 조회: 등록 즉시 나오고 페르소나는 나가지 않는다
        getAs(memberToken, "/characters")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[?(@.code == 'lumi-" + tag + "')].name").value("루미"));
        getAs(memberToken, "/characters/" + characterId)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.name").value("루미"))
                .andExpect(jsonPath("$.personaProfile").doesNotExist());

        // 회원이 그 캐릭터와 대화방을 열면 등록한 첫 인사가 온다
        postAs(memberToken, "/chats/" + characterId, "")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.characterId").value(String.valueOf(characterId)))
                .andExpect(jsonPath("$.lastMessage.text").value("안녕, 나는 루미야!"));
    }

    @Test
    void create_duplicateCode_returns_409() throws Exception {
        String body = characterJson(existingGroupId, "lumi-" + tag);
        postAs(adminToken, "/admin/characters", body).andExpect(status().isCreated());
        postAs(adminToken, "/admin/characters", body)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("CODE_ALREADY_EXISTS"));
    }

    @Test
    void create_unknownGroup_returns_400() throws Exception {
        postAs(adminToken, "/admin/characters", characterJson(999999999L, "lumi-" + tag))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
    }

    @Test
    void create_missingOrInvalidValues_return_400() throws Exception {
        String code = "lumi-" + tag;
        // 필수 값(페르소나) 없음
        postAs(adminToken, "/admin/characters", """
                {"groupId": %d, "code": "%s", "name": "루미", "nameEn": "LUMI", "shortBio": "소개", "bio": "상세",
                 "initialMessage": "안녕", "themeColor": "#7A5CFF", "avatarBgColor": "#EFEAFF"}
                """.formatted(existingGroupId, code))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
        // 코드 형식 (대문자·공백 불가)
        postAs(adminToken, "/admin/characters", characterJson(existingGroupId, "Lumi One"))
                .andExpect(status().isBadRequest());
        // 색 형식
        postAs(adminToken, "/admin/characters", characterJson(existingGroupId, code, "\"themeColor\": \"purple\""))
                .andExpect(status().isBadRequest());
        // 선제발화 간격: 최소가 최대보다 큼
        postAs(adminToken, "/admin/characters", characterJson(existingGroupId, code,
                "\"proactiveMinHours\": 8", "\"proactiveMaxHours\": 4"))
                .andExpect(status().isBadRequest());
        // 최소만 보냈는데 기본 최대(6)보다 큼
        postAs(adminToken, "/admin/characters", characterJson(existingGroupId, code, "\"proactiveMinHours\": 10"))
                .andExpect(status().isBadRequest());

        entityManager.flush();
        assertThat(jdbcTemplate.queryForObject(
                "SELECT count(*) FROM characters WHERE code = ?", Long.class, code)).isZero();
    }

    // ===== 권한 =====

    @Test
    void memberToken_returns_403() throws Exception {
        postAs(memberToken, "/admin/characters", characterJson(existingGroupId, "lumi-" + tag))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("ADMIN_REQUIRED"));
        postAs(memberToken, "/admin/character-groups", "{\"code\": \"g-" + tag + "\", \"name\": \"그룹\", \"context\": \"배경\"}")
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("ADMIN_REQUIRED"));
        getAs(memberToken, "/admin/character-groups")
                .andExpect(status().isForbidden());

        entityManager.flush();
        assertThat(jdbcTemplate.queryForObject(
                "SELECT count(*) FROM characters WHERE code = ?", Long.class, "lumi-" + tag)).isZero();
    }

    @Test
    void withoutToken_returns_401() throws Exception {
        mockMvc.perform(post("/admin/characters").contentType(MediaType.APPLICATION_JSON)
                        .content(characterJson(existingGroupId, "lumi-" + tag)))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("UNAUTHORIZED"));
    }
}
