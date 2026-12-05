package com.peachfive.peachtalk.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.matchesPattern;
import static org.hamcrest.Matchers.nullValue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import com.peachfive.peachtalk.common.security.JwtProvider;
import com.peachfive.peachtalk.photocard.service.PhotocardDrawService;
import com.peachfive.peachtalk.subscription.entity.Subscription;
import com.peachfive.peachtalk.subscription.repository.SubscriptionRepository;
import com.peachfive.peachtalk.user.entity.Member;
import com.peachfive.peachtalk.user.repository.MemberRepository;
import jakarta.persistence.EntityManager;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockMultipartHttpServletRequestBuilder;
import org.springframework.transaction.annotation.Transactional;

// 관리자 포토카드 등록·등급 지정·등급 확률 설정 API (S15P31C109-381)를 실제 앱 설정·로컬 DB·가짜 저장소로 확인한다
// 캐릭터는 테스트마다 새로 만들어 기존 캐릭터의 포토카드와 섞이지 않게 한다
// @Transactional: 테스트마다 끝나면 DB는 롤백된다
@SpringBootTest
@AutoConfigureMockMvc
@Transactional
class AdminPhotocardApiTest {

    private static final byte[] PNG = {(byte) 0x89, 'P', 'N', 'G', '\r', '\n', 0x1A, '\n', 1, 2, 3};
    private static final byte[] GIF = {'G', 'I', 'F', '8', '9', 'a', 1, 2, 3};

    @Autowired private MockMvc mockMvc;
    @Autowired private MemberRepository memberRepository;
    @Autowired private SubscriptionRepository subscriptionRepository;
    @Autowired private JdbcTemplate jdbcTemplate;
    @Autowired private JwtProvider jwtProvider;
    @Autowired private PhotocardDrawService photocardDrawService;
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

    // ===== 도우미 =====

    private Member createMember(String prefix) {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        Member created = memberRepository.saveAndFlush(new Member(prefix + "-" + suffix + "@example.com",
                "hashed", prefix.charAt(0) + suffix, LocalDate.of(2001, 3, 14), null));
        subscriptionRepository.saveAndFlush(Subscription.free(created.getId()));
        return created;
    }

    private Long newCharacter() {
        String code = "card-" + UUID.randomUUID().toString().substring(0, 8);
        return jdbcTemplate.queryForObject("""
                INSERT INTO characters (group_id, code, name, name_en, short_bio, bio, initial_message,
                                        theme_color, avatar_bg_color, persona_profile, persona_version)
                VALUES ((SELECT id FROM character_groups ORDER BY id LIMIT 1), ?, '카드', 'CARD', '한 줄 소개',
                        '상세 소개', '안녕!', '#FF8FA3', '#FFE5EC', '이름: 카드', 1)
                RETURNING id
                """, Long.class, code);
    }

    private ResultActions register(String token, Long ofCharacterId, String gradeCode, byte[] image) throws Exception {
        MockMultipartHttpServletRequestBuilder request =
                multipart("/admin/characters/{characterId}/photocards", ofCharacterId);
        if (image != null) {
            request.file(new MockMultipartFile("image", "card.png", MediaType.IMAGE_PNG_VALUE, image));
        }
        if (gradeCode != null) {
            request.param("gradeCode", gradeCode);
        }
        return mockMvc.perform(request.header(HttpHeaders.AUTHORIZATION, "Bearer " + token));
    }

    // 등록하고 새 카드의 ID를 돌려준다
    private Long registered(String gradeCode) throws Exception {
        String body = register(adminToken, characterId, gradeCode, PNG).andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        return ((Number) JsonPath.read(body, "$.id")).longValue();
    }

    private ResultActions list(String token) throws Exception {
        return mockMvc.perform(get("/admin/characters/{characterId}/photocards", characterId)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token));
    }

    private ResultActions saveRates(String legendary, String rare, String common) throws Exception {
        return saveRatesBody("""
                {"rates": [
                  {"gradeCode": "LEGENDARY", "ratePercent": %s},
                  {"gradeCode": "RARE", "ratePercent": %s},
                  {"gradeCode": "COMMON", "ratePercent": %s}
                ]}
                """.formatted(legendary, rare, common));
    }

    private ResultActions saveRatesBody(String body) throws Exception {
        return mockMvc.perform(put("/admin/characters/{characterId}/photocard-rates", characterId)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content(body));
    }

    private String gradeRate(String gradeCode) {
        return "$.gradeRates[?(@.gradeCode == '" + gradeCode + "')]";
    }

    // ===== 권한 =====

    @Test
    void member_cannotUseAdminPhotocardApi() throws Exception {
        list(memberToken).andExpect(status().isForbidden());
        register(memberToken, characterId, "COMMON", PNG).andExpect(status().isForbidden());
    }

    // ===== 등록·목록 =====

    @Test
    void list_newCharacter_hasNoCards_andAllGradesWithoutRate() throws Exception {
        list(adminToken)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.photocards", hasSize(0)))
                .andExpect(jsonPath("$.gradeRates", hasSize(3)))
                // 높은 등급이 먼저
                .andExpect(jsonPath("$.gradeRates[0].gradeCode").value("LEGENDARY"))
                .andExpect(jsonPath("$.gradeRates[0].gradeName").value("전설"))
                .andExpect(jsonPath("$.gradeRates[0].ratePercent").value(nullValue()))
                .andExpect(jsonPath("$.gradeRates[0].cardCount").value(0))
                .andExpect(jsonPath("$.gradeRates[2].gradeCode").value("COMMON"));
    }

    @Test
    void register_savesCard_andAdminCanSeeImage() throws Exception {
        String body = register(adminToken, characterId, "RARE", PNG)
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.id").isNumber())
                .andExpect(jsonPath("$.characterId").value(characterId))
                .andExpect(jsonPath("$.gradeCode").value("RARE"))
                .andExpect(jsonPath("$.gradeName").value("희귀"))
                .andExpect(jsonPath("$.ownerCount").value(0))
                .andExpect(jsonPath("$.imageUrl",
                        matchesPattern(".*/images/photocards/" + characterId + "/[0-9a-f]{32}\\.png$")))
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        String imageUrl = JsonPath.read(body, "$.imageUrl");
        String imagePath = imageUrl.substring(imageUrl.indexOf("/images/"));

        list(adminToken)
                .andExpect(jsonPath("$.photocards", hasSize(1)))
                .andExpect(jsonPath(gradeRate("RARE") + ".cardCount").value(1));

        // 관리자는 얻지 않은 카드도 볼 수 있고, 얻지 않은 회원은 볼 수 없다
        mockMvc.perform(get(imagePath).header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(content().bytes(PNG));
        mockMvc.perform(get(imagePath).header(HttpHeaders.AUTHORIZATION, "Bearer " + memberToken))
                .andExpect(status().isNotFound());
    }

    @Test
    void register_invalidInput_isRejected() throws Exception {
        register(adminToken, characterId, "COMMON", null)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
        register(adminToken, characterId, null, PNG).andExpect(status().isBadRequest());
        register(adminToken, characterId, "MYTHIC", PNG).andExpect(status().isBadRequest());
        register(adminToken, characterId, "COMMON", GIF).andExpect(status().isUnprocessableEntity());
        register(adminToken, 999_999_999L, "COMMON", PNG).andExpect(status().isNotFound());

        list(adminToken).andExpect(jsonPath("$.photocards", hasSize(0)));
    }

    // ===== 등급 변경·삭제 =====

    @Test
    void changeGrade_updatesCard() throws Exception {
        Long cardId = registered("COMMON");

        mockMvc.perform(patch("/admin/photocards/{id}", cardId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"gradeCode\": \"LEGENDARY\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.gradeCode").value("LEGENDARY"))
                .andExpect(jsonPath("$.gradeName").value("전설"));

        mockMvc.perform(patch("/admin/photocards/{id}", cardId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"gradeCode\": \"MYTHIC\"}"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void delete_unownedCard_isRemoved_butOwnedCardIsKept() throws Exception {
        Long unowned = registered("COMMON");
        Long owned = registered("COMMON");
        jdbcTemplate.update("INSERT INTO member_photocards (member_id, photocard_id) VALUES (?, ?)",
                member.getId(), owned);

        mockMvc.perform(delete("/admin/photocards/{id}", unowned)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken))
                .andExpect(status().isNoContent());
        mockMvc.perform(delete("/admin/photocards/{id}", owned)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("PHOTOCARD_ALREADY_OWNED"));

        list(adminToken)
                .andExpect(jsonPath("$.photocards", hasSize(1)))
                .andExpect(jsonPath("$.photocards[0].id").value(owned))
                .andExpect(jsonPath("$.photocards[0].ownerCount").value(1));
    }

    // ===== 등급 확률 =====

    @Test
    void saveRates_sum100_isSaved_andCanBeChanged() throws Exception {
        saveRates("5", "10", "85")
                .andExpect(status().isOk())
                .andExpect(jsonPath(gradeRate("LEGENDARY") + ".ratePercent").value(5.0))
                .andExpect(jsonPath(gradeRate("RARE") + ".ratePercent").value(10.0))
                .andExpect(jsonPath(gradeRate("COMMON") + ".ratePercent").value(85.0));

        // 소수도 되고, 다시 저장하면 통째로 바뀐다
        saveRates("0.5", "9.5", "90")
                .andExpect(status().isOk())
                .andExpect(jsonPath(gradeRate("LEGENDARY") + ".ratePercent").value(0.5));
        list(adminToken).andExpect(jsonPath(gradeRate("COMMON") + ".ratePercent").value(90.0));
    }

    @Test
    void saveRates_invalid_isRejected_andNothingChanges() throws Exception {
        // 합이 100이 아님
        saveRates("5", "10", "80")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
        saveRates("50", "50", "50").andExpect(status().isBadRequest());
        // 음수, 소수 셋째 자리
        saveRates("-1", "11", "90").andExpect(status().isBadRequest());
        saveRates("0.005", "9.995", "90").andExpect(status().isBadRequest());
        // 등급이 빠짐, 없는 등급, 중복
        saveRatesBody("{\"rates\": [{\"gradeCode\": \"COMMON\", \"ratePercent\": 100}]}")
                .andExpect(status().isBadRequest());
        saveRatesBody("{\"rates\": [{\"gradeCode\": \"MYTHIC\", \"ratePercent\": 100}]}")
                .andExpect(status().isBadRequest());
        saveRatesBody("""
                {"rates": [{"gradeCode": "COMMON", "ratePercent": 50}, {"gradeCode": "COMMON", "ratePercent": 50}]}
                """).andExpect(status().isBadRequest());
        saveRatesBody("{}").andExpect(status().isBadRequest());

        // 등급은 높은 순서라 [2]가 일반(COMMON)
        list(adminToken).andExpect(jsonPath("$.gradeRates[2].ratePercent").value(nullValue()));
    }

    // ===== 뽑기와 이어지는지 =====

    // 관리자가 넣은 카드와 확률로 실제 뽑기가 된다 (379)
    @Test
    void registeredCardAndRates_areUsedByDraw() throws Exception {
        Long cardId = registered("RARE");
        saveRates("0", "100", "0").andExpect(status().isOk());

        Optional<Long> last = Optional.empty();
        for (int i = 0; i < 50; i++) {
            last = photocardDrawService.countAndDraw(member.getId(), characterId);
        }

        assertThat(last).contains(cardId);
        list(adminToken).andExpect(jsonPath("$.photocards[0].ownerCount").value(1));
    }
}
