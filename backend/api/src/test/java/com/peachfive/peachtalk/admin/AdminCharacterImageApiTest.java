package com.peachfive.peachtalk.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.matchesPattern;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import com.peachfive.peachtalk.common.security.JwtProvider;
import com.peachfive.peachtalk.common.storage.FakeImageStorage;
import com.peachfive.peachtalk.common.storage.ImageFileValidator;
import com.peachfive.peachtalk.subscription.entity.Subscription;
import com.peachfive.peachtalk.subscription.repository.SubscriptionRepository;
import com.peachfive.peachtalk.user.entity.Member;
import com.peachfive.peachtalk.user.repository.MemberRepository;
import jakarta.persistence.EntityManager;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.transaction.TestTransaction;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockMultipartHttpServletRequestBuilder;
import org.springframework.transaction.annotation.Transactional;

// 관리자 캐릭터 사진 올리기·정리 API (S15P31C109-360)를 실제 앱 설정·로컬 DB·가짜 저장소로 확인한다
// - POST /api/admin/characters/{id}/images (multipart image + type)
// - PUT  /api/admin/characters/{id}/images ({ galleryImageIds, backgroundImageId })
// - 관리자 캐릭터 상세(339)와 앱 캐릭터 조회(359)에 바로 반영되는지
// 캐릭터는 테스트마다 새로 만들어 기존 캐릭터와 섞이지 않게 한다
// @Transactional: 테스트마다 끝나면 DB는 롤백된다
// 파일 정리는 "커밋된 뒤(또는 롤백된 뒤)"에 일어나므로, 그 테스트만 TestTransaction으로 직접 끝내고 @AfterEach에서 데이터를 지운다
@SpringBootTest
@AutoConfigureMockMvc
@Transactional
class AdminCharacterImageApiTest {

    private static final byte[] PNG = {(byte) 0x89, 'P', 'N', 'G', '\r', '\n', 0x1A, '\n', 1, 2, 3};
    private static final byte[] JPEG = {(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xE0, 1, 2, 3};
    private static final byte[] GIF = {'G', 'I', 'F', '8', '9', 'a', 1, 2, 3};

    @Autowired private MockMvc mockMvc;
    @Autowired private MemberRepository memberRepository;
    @Autowired private SubscriptionRepository subscriptionRepository;
    @Autowired private JdbcTemplate jdbcTemplate;
    @Autowired private JwtProvider jwtProvider;
    @Autowired private EntityManager entityManager;
    @Autowired private FakeImageStorage imageStorage;

    private final List<Long> memberIds = new ArrayList<>();
    private final List<Long> characterIds = new ArrayList<>();
    private boolean committed;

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
        characterId = newCharacter();
    }

    // 직접 커밋한 테스트는 롤백되지 않으므로 만든 데이터를 지운다
    @AfterEach
    void cleanUpCommittedData() {
        if (!committed) {
            return;
        }
        for (Long id : characterIds) {
            jdbcTemplate.update("DELETE FROM character_images WHERE character_id = ?", id);
            jdbcTemplate.update("DELETE FROM characters WHERE id = ?", id);
        }
        for (Long id : memberIds) {
            jdbcTemplate.update("DELETE FROM subscriptions WHERE member_id = ?", id);
            jdbcTemplate.update("DELETE FROM members WHERE id = ?", id);
        }
    }

    // ===== 도우미 =====

    private Member createMember(String prefix) {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        Member created = memberRepository.saveAndFlush(new Member(prefix + "-" + suffix + "@example.com",
                "hashed", prefix.charAt(0) + suffix, LocalDate.of(2001, 3, 14), null));
        subscriptionRepository.saveAndFlush(Subscription.free(created.getId()));
        memberIds.add(created.getId());
        return created;
    }

    private Long newCharacter() {
        String code = "img-" + UUID.randomUUID().toString().substring(0, 8);
        Long id = jdbcTemplate.queryForObject("""
                INSERT INTO characters (group_id, code, name, name_en, short_bio, bio, initial_message,
                                        theme_color, avatar_bg_color, persona_profile, persona_version)
                VALUES ((SELECT id FROM character_groups ORDER BY id LIMIT 1), ?, '사진', 'PHOTO', '한 줄 소개',
                        '상세 소개', '안녕!', '#FF8FA3', '#FFE5EC', '이름: 사진', 1)
                RETURNING id
                """, Long.class, code);
        characterIds.add(id);
        entityManager.clear();
        return id;
    }

    // 사진이 이미 등록된 상태를 만든다 (가짜 저장소에 파일 + DB에 키). 돌려주는 값은 사진 ID
    private Long givenImage(Long ownerId, String type, int sortOrder) {
        String folder = type.equals("GALLERY") ? "gallery" : "background";
        String key = "characters/" + ownerId + "/" + folder + "/" + UUID.randomUUID().toString().replace("-", "") + ".png";
        imageStorage.upload(key, ImageFileValidator.validate(PNG));
        Long id = jdbcTemplate.queryForObject("""
                INSERT INTO character_images (character_id, image_type, image_key, sort_order)
                VALUES (?, ?, ?, ?) RETURNING id
                """, Long.class, ownerId, type, key, sortOrder);
        entityManager.clear();
        return id;
    }

    private String keyOf(Long imageId) {
        entityManager.flush();
        return jdbcTemplate.queryForObject("SELECT image_key FROM character_images WHERE id = ?", String.class, imageId);
    }

    private int sortOrderOf(Long imageId) {
        entityManager.flush();
        return jdbcTemplate.queryForObject("SELECT sort_order FROM character_images WHERE id = ?", Integer.class, imageId);
    }

    private boolean rowExists(Long imageId) {
        entityManager.flush();
        return jdbcTemplate.queryForObject("SELECT count(*) FROM character_images WHERE id = ?", Integer.class, imageId) == 1;
    }

    private int galleryCount() {
        entityManager.flush();
        return jdbcTemplate.queryForObject(
                "SELECT count(*) FROM character_images WHERE character_id = ? AND image_type = 'GALLERY'",
                Integer.class, characterId);
    }

    private static MockMultipartFile image(byte[] content) {
        return new MockMultipartFile("image", "photo", MediaType.IMAGE_PNG_VALUE, content);
    }

    private ResultActions upload(String token, Long targetId, MockMultipartFile file, String type) throws Exception {
        MockMultipartHttpServletRequestBuilder builder = multipart("/admin/characters/" + targetId + "/images");
        if (file != null) {
            builder.file(file);
        }
        if (type != null) {
            builder.param("type", type);
        }
        return mockMvc.perform(builder.header(HttpHeaders.AUTHORIZATION, "Bearer " + token));
    }

    private ResultActions upload(String type, byte[] content) throws Exception {
        return upload(adminToken, characterId, image(content), type);
    }

    private ResultActions arrange(String token, Long targetId, String json) throws Exception {
        return mockMvc.perform(put("/admin/characters/" + targetId + "/images")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON)
                .content(json));
    }

    private ResultActions arrange(String json) throws Exception {
        return arrange(adminToken, characterId, json);
    }

    private static String arrangeJson(Long backgroundImageId, Long... galleryImageIds) {
        String ids = String.join(", ", Arrays.stream(galleryImageIds).map(String::valueOf).toList());
        return "{\"galleryImageIds\": [" + ids + "], \"backgroundImageId\": " + backgroundImageId + "}";
    }

    private static Long idOf(ResultActions result) throws Exception {
        String body = result.andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        return ((Number) JsonPath.read(body, "$.id")).longValue();
    }

    private void commit() {
        committed = true;
        TestTransaction.flagForCommit();
        TestTransaction.end();
    }

    private void rollback() {
        committed = true; // 롤백돼도 커밋된 데이터가 없으면 지울 것이 없을 뿐이다
        TestTransaction.flagForRollback();
        TestTransaction.end();
    }

    // ===== 올리기: 갤러리 =====

    @Test
    void uploadGallery_first_returns_201_withSortOrder0_andStoresFile() throws Exception {
        ResultActions result = upload("GALLERY", PNG)
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.type").value("GALLERY"))
                .andExpect(jsonPath("$.sortOrder").value(0))
                .andExpect(jsonPath("$.imageUrl", matchesPattern(
                        ".*/characters/" + characterId + "/gallery/[0-9a-f]{32}\\.png")));

        Long id = idOf(result);
        String key = keyOf(id);
        assertThat(imageStorage.contains(key)).isTrue();
        assertThat(sortOrderOf(id)).isZero();
    }

    @Test
    void uploadGallery_appendsAfterLargestSortOrder() throws Exception {
        givenImage(characterId, "GALLERY", 0);
        givenImage(characterId, "GALLERY", 5); // 정리 뒤 빈 번호가 있어도 가장 큰 값 다음에 붙는다

        upload("GALLERY", JPEG)
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.sortOrder").value(6))
                .andExpect(jsonPath("$.imageUrl", matchesPattern(".*\\.jpg")));
    }

    @Test
    void uploadGallery_atLimit_returns_409_andAddsNothing() throws Exception {
        for (int order = 0; order < 10; order++) {
            givenImage(characterId, "GALLERY", order);
        }

        upload("GALLERY", PNG)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("CHARACTER_IMAGE_LIMIT_EXCEEDED"))
                .andExpect(jsonPath("$.message").value("갤러리 사진은 최대 10장까지 등록할 수 있습니다."));

        assertThat(galleryCount()).isEqualTo(10);
    }

    @Test
    void uploadGallery_backgroundDoesNotCountTowardLimit() throws Exception {
        for (int order = 0; order < 9; order++) {
            givenImage(characterId, "GALLERY", order);
        }
        givenImage(characterId, "BACKGROUND", 0);

        upload("GALLERY", PNG).andExpect(status().isCreated()).andExpect(jsonPath("$.sortOrder").value(9));
    }

    @Test
    void failedSave_deletesNewlyUploadedFile_onRollback() throws Exception {
        Long id = idOf(upload("GALLERY", PNG).andExpect(status().isCreated()));
        String newKey = keyOf(id);
        assertThat(imageStorage.contains(newKey)).isTrue();

        rollback();

        assertThat(imageStorage.contains(newKey)).isFalse();
    }

    // ===== 올리기: 배경 =====

    @Test
    void uploadBackground_whenNone_createsWithSortOrder0() throws Exception {
        ResultActions result = upload("BACKGROUND", PNG)
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.type").value("BACKGROUND"))
                .andExpect(jsonPath("$.sortOrder").value(0))
                .andExpect(jsonPath("$.imageUrl", matchesPattern(
                        ".*/characters/" + characterId + "/background/[0-9a-f]{32}\\.png")));

        assertThat(imageStorage.contains(keyOf(idOf(result)))).isTrue();
    }

    @Test
    void uploadBackground_whenExists_keepsId_changesKey_andDeletesOldFileAfterCommit() throws Exception {
        Long backgroundId = givenImage(characterId, "BACKGROUND", 0);
        String oldKey = keyOf(backgroundId);

        upload("BACKGROUND", JPEG)
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.id").value(backgroundId));
        String newKey = keyOf(backgroundId);
        assertThat(newKey).isNotEqualTo(oldKey).endsWith(".jpg");
        // 커밋 전에는 옛 파일이 남아 있다 (저장이 실패하면 옛 배경을 계속 써야 하므로)
        assertThat(imageStorage.contains(oldKey)).isTrue();

        commit();

        assertThat(imageStorage.contains(oldKey)).isFalse();
        assertThat(imageStorage.contains(newKey)).isTrue();
        imageStorage.delete(newKey);
    }

    // ===== 올리기: 거부 =====

    @Test
    void upload_withoutImage_returns_400() throws Exception {
        upload(adminToken, characterId, null, "GALLERY")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.message").value("사진 파일을 선택해 주세요."));
    }

    @Test
    void upload_emptyFile_returns_400() throws Exception {
        upload("GALLERY", new byte[0])
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("사진 파일을 선택해 주세요."));
    }

    @Test
    void upload_withoutOrWrongType_returns_400() throws Exception {
        upload(adminToken, characterId, image(PNG), null)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.message").value("사진 종류는 GALLERY 또는 BACKGROUND여야 합니다."));
        upload("gallery", PNG).andExpect(status().isBadRequest()); // 대소문자를 구분한다
        upload("PROFILE", PNG).andExpect(status().isBadRequest());

        assertThat(galleryCount()).isZero();
    }

    @Test
    void upload_notJpgOrPng_returns_422() throws Exception {
        upload("GALLERY", GIF)
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("INVALID_FILE_TYPE"));
        assertThat(galleryCount()).isZero();
    }

    @Test
    void upload_over5MB_returns_413() throws Exception {
        byte[] big = Arrays.copyOf(PNG, 5 * 1024 * 1024 + 1);
        upload("GALLERY", big)
                .andExpect(status().isPayloadTooLarge())
                .andExpect(jsonPath("$.code").value("FILE_TOO_LARGE"));
    }

    @Test
    void upload_unknownCharacter_returns_404() throws Exception {
        upload(adminToken, 999999999L, image(PNG), "GALLERY")
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("NOT_FOUND"));
    }

    // ===== 정리 =====

    @Test
    void arrange_reordersGallery_fromZero() throws Exception {
        Long a = givenImage(characterId, "GALLERY", 0);
        Long b = givenImage(characterId, "GALLERY", 1);
        Long c = givenImage(characterId, "GALLERY", 4);

        arrange(arrangeJson(null, c, a, b))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.galleryImages.length()").value(3))
                .andExpect(jsonPath("$.galleryImages[0].id").value(c))
                .andExpect(jsonPath("$.galleryImages[0].sortOrder").value(0))
                .andExpect(jsonPath("$.galleryImages[0].type").value("GALLERY"))
                .andExpect(jsonPath("$.galleryImages[0].imageUrl").value(imageStorage.toUrl(keyOf(c))))
                .andExpect(jsonPath("$.galleryImages[1].id").value(a))
                .andExpect(jsonPath("$.galleryImages[1].sortOrder").value(1))
                .andExpect(jsonPath("$.galleryImages[2].id").value(b))
                .andExpect(jsonPath("$.galleryImages[2].sortOrder").value(2))
                .andExpect(jsonPath("$.backgroundImage").isEmpty());

        assertThat(sortOrderOf(c)).isZero();
        assertThat(sortOrderOf(a)).isEqualTo(1);
        assertThat(sortOrderOf(b)).isEqualTo(2);
    }

    @Test
    void arrange_keepsBackground_whenItsIdIsSent() throws Exception {
        Long gallery = givenImage(characterId, "GALLERY", 0);
        Long background = givenImage(characterId, "BACKGROUND", 0);

        arrange(arrangeJson(background, gallery))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.backgroundImage.id").value(background))
                .andExpect(jsonPath("$.backgroundImage.type").value("BACKGROUND"))
                .andExpect(jsonPath("$.backgroundImage.sortOrder").value(0));

        assertThat(rowExists(background)).isTrue();
    }

    @Test
    void arrange_deletesMissingGalleryAndNullBackground_andFilesAfterCommit() throws Exception {
        Long kept = givenImage(characterId, "GALLERY", 0);
        Long dropped = givenImage(characterId, "GALLERY", 1);
        Long background = givenImage(characterId, "BACKGROUND", 0);
        String keptKey = keyOf(kept);
        String droppedKey = keyOf(dropped);
        String backgroundKey = keyOf(background);

        arrange(arrangeJson(null, kept))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.galleryImages.length()").value(1))
                .andExpect(jsonPath("$.galleryImages[0].id").value(kept))
                .andExpect(jsonPath("$.backgroundImage").isEmpty());
        assertThat(rowExists(dropped)).isFalse();
        assertThat(rowExists(background)).isFalse();
        // 파일은 커밋된 뒤에 지운다
        assertThat(imageStorage.contains(droppedKey)).isTrue();

        commit();

        assertThat(imageStorage.contains(droppedKey)).isFalse();
        assertThat(imageStorage.contains(backgroundKey)).isFalse();
        assertThat(imageStorage.contains(keptKey)).isTrue();
        imageStorage.delete(keptKey);
    }

    @Test
    void arrange_emptyList_deletesAllGallery() throws Exception {
        givenImage(characterId, "GALLERY", 0);
        givenImage(characterId, "GALLERY", 1);

        arrange("{\"galleryImageIds\": []}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.galleryImages.length()").value(0));

        assertThat(galleryCount()).isZero();
    }

    @Test
    void arrange_invalidRequests_return_400_andChangeNothing() throws Exception {
        Long a = givenImage(characterId, "GALLERY", 0);
        Long b = givenImage(characterId, "GALLERY", 1);
        Long background = givenImage(characterId, "BACKGROUND", 0);
        Long otherCharacterImage = givenImage(newCharacter(), "GALLERY", 0);

        arrange("{\"backgroundImageId\": " + background + "}")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.message").value("galleryImageIds는 필수입니다."));
        arrange(arrangeJson(background, a, a, b))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("같은 사진 ID가 중복되어 있습니다."));
        arrange(arrangeJson(background, a, otherCharacterImage))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("이 캐릭터의 갤러리 사진이 아닌 ID가 있습니다."));
        arrange(arrangeJson(null, a, b, background)) // 배경 ID를 갤러리 목록에 넣음
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("이 캐릭터의 갤러리 사진이 아닌 ID가 있습니다."));
        arrange(arrangeJson(a, b)) // 갤러리 사진 ID를 배경으로 보냄
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("이 캐릭터의 배경 사진이 아닙니다."));

        assertThat(rowExists(a)).isTrue();
        assertThat(rowExists(b)).isTrue();
        assertThat(rowExists(background)).isTrue();
        assertThat(sortOrderOf(b)).isEqualTo(1);
    }

    @Test
    void arrange_backgroundIdWhenNoBackground_returns_400() throws Exception {
        Long a = givenImage(characterId, "GALLERY", 0);

        arrange(arrangeJson(123456789L, a))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("이 캐릭터의 배경 사진이 아닙니다."));
    }

    @Test
    void arrange_unknownCharacter_returns_404() throws Exception {
        arrange(adminToken, 999999999L, "{\"galleryImageIds\": []}")
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("NOT_FOUND"));
    }

    // ===== 권한 =====

    @Test
    void nonAdmin_returns_403_forUploadAndArrange() throws Exception {
        Long a = givenImage(characterId, "GALLERY", 0);

        upload(memberToken, characterId, image(PNG), "GALLERY")
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("ADMIN_REQUIRED"));
        arrange(memberToken, characterId, "{\"galleryImageIds\": []}")
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("ADMIN_REQUIRED"));

        assertThat(rowExists(a)).isTrue();
        assertThat(galleryCount()).isEqualTo(1);
    }

    // ===== 다른 조회에 반영 =====

    @Test
    void adminDetail_includesImages_andProfileIsFirstGallery() throws Exception {
        Long second = givenImage(characterId, "GALLERY", 1);
        Long first = givenImage(characterId, "GALLERY", 0);
        Long background = givenImage(characterId, "BACKGROUND", 0);

        mockMvc.perform(get("/admin/characters/" + characterId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.profileImageUrl").value(imageStorage.toUrl(keyOf(first))))
                .andExpect(jsonPath("$.galleryImages.length()").value(2))
                .andExpect(jsonPath("$.galleryImages[0].id").value(first))
                .andExpect(jsonPath("$.galleryImages[1].id").value(second))
                .andExpect(jsonPath("$.backgroundImage.id").value(background))
                .andExpect(jsonPath("$.backgroundImage.imageUrl").value(imageStorage.toUrl(keyOf(background))));
    }

    @Test
    void adminDetail_noImages_returnsEmptyGalleryAndNulls() throws Exception {
        mockMvc.perform(get("/admin/characters/" + characterId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.profileImageUrl").isEmpty())
                .andExpect(jsonPath("$.galleryImages.length()").value(0))
                .andExpect(jsonPath("$.backgroundImage").isEmpty());
    }

    @Test
    void uploadAndArrange_areShownInAppCharacterDetail() throws Exception {
        Long first = idOf(upload("GALLERY", PNG).andExpect(status().isCreated()));
        Long second = idOf(upload("GALLERY", PNG).andExpect(status().isCreated()));
        Long background = idOf(upload("BACKGROUND", PNG).andExpect(status().isCreated()));

        // 순서를 바꾸면 앱 대표 사진(profileImageUrl)도 바뀐다
        arrange(arrangeJson(background, second, first)).andExpect(status().isOk());

        mockMvc.perform(get("/characters/" + characterId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + memberToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.profileImageUrl").value(imageStorage.toUrl(keyOf(second))))
                .andExpect(jsonPath("$.backgroundImageUrl").value(imageStorage.toUrl(keyOf(background))))
                .andExpect(jsonPath("$.galleryImages[0].id").value(String.valueOf(second)))
                .andExpect(jsonPath("$.galleryImages[1].id").value(String.valueOf(first)));

        // 올린 사진은 앱 회원이 이미지 조회 API로 받을 수 있다
        mockMvc.perform(get("/images/" + keyOf(second))
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + memberToken))
                .andExpect(status().isOk());
    }
}
