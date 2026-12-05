package com.peachfive.peachtalk.character;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import com.peachfive.peachtalk.character.entity.Character;
import com.peachfive.peachtalk.character.repository.CharacterRepository;
import com.peachfive.peachtalk.common.security.JwtProvider;
import com.peachfive.peachtalk.common.storage.FakeImageStorage;
import com.peachfive.peachtalk.common.storage.ImageFileValidator;
import com.peachfive.peachtalk.user.entity.Member;
import com.peachfive.peachtalk.user.repository.MemberRepository;
import jakarta.persistence.EntityManager;
import java.nio.charset.StandardCharsets;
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

// 캐릭터 갤러리·배경 사진 조회 (S15P31C109-359). 실제 앱 설정·로컬 DB·가짜 저장소로 확인한다
// - GET /api/characters, GET /api/characters/{id}의 galleryImages·backgroundImageUrl·profileImageUrl
// - GET /api/images/characters/{id}/gallery|background/... (CharacterImageAccessPolicy)
// 캐릭터는 테스트마다 새로 만들어 기존 캐릭터(피치걸스)와 섞이지 않게 한다
// 사진 주소는 imageStorage.toUrl로 만들어 비교한다 (로컬 STORAGE_BASE_URL 값과 상관없이 통과하도록)
// @Transactional: 테스트마다 끝나면 DB는 롤백된다
@SpringBootTest
@AutoConfigureMockMvc
@Transactional
class CharacterImageApiTest {

    private static final byte[] PNG = {(byte) 0x89, 'P', 'N', 'G', '\r', '\n', 0x1A, '\n', 1, 2, 3};

    @Autowired private MockMvc mockMvc;
    @Autowired private MemberRepository memberRepository;
    @Autowired private CharacterRepository characterRepository;
    @Autowired private JdbcTemplate jdbcTemplate;
    @Autowired private JwtProvider jwtProvider;
    @Autowired private EntityManager entityManager;
    @Autowired private FakeImageStorage imageStorage;

    private String accessToken;
    private Long groupId;

    @BeforeEach
    void setUp() {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        Member member = memberRepository.saveAndFlush(new Member("chimg-" + suffix + "@example.com",
                "hashed", "c" + suffix, LocalDate.of(2001, 3, 14), null));
        accessToken = jwtProvider.createAccessToken(member.getId(), member.getRole().name());
        groupId = jdbcTemplate.queryForObject("SELECT id FROM character_groups ORDER BY id LIMIT 1", Long.class);
    }

    // ===== 도우미 =====

    private Long newCharacter() {
        String code = "img-" + UUID.randomUUID().toString().substring(0, 8);
        Character character = characterRepository.saveAndFlush(Character.create(groupId, code, "루미", "LUMI",
                "별을 좋아하는 루미예요.", "다른 세계에서 온 가수.", "안녕, 나는 루미야!", null,
                "#7A5CFF", "#EFEAFF", "이름: 루미", null, 2, 6));
        return character.getId();
    }

    // 사진이 등록된 상태를 만든다 (DB에 키). 관리자 등록 API가 아직 없어 SQL로 넣는다
    private String givenImage(Long characterId, String type, int sortOrder) {
        String folder = type.equals("GALLERY") ? "gallery" : "background";
        String key = "characters/" + characterId + "/" + folder + "/" + UUID.randomUUID().toString().substring(0, 8) + ".png";
        jdbcTemplate.update("INSERT INTO character_images (character_id, image_type, image_key, sort_order) VALUES (?, ?, ?, ?)",
                characterId, type, key, sortOrder);
        entityManager.clear();
        return key;
    }

    // 가짜 저장소에 파일까지 올린다 (이미지 조회 API로 실제로 받을 수 있는 상태)
    private String givenStoredImage(Long characterId, String type) {
        String key = givenImage(characterId, type, 0);
        imageStorage.upload(key, ImageFileValidator.validate(PNG));
        return key;
    }

    private Long imageIdOf(String key) {
        return jdbcTemplate.queryForObject("SELECT id FROM character_images WHERE image_key = ?", Long.class, key);
    }

    private String url(String key) {
        return imageStorage.toUrl(key);
    }

    private ResultActions getAs(String path) throws Exception {
        return mockMvc.perform(get(path).header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken));
    }

    // 목록 응답에서 한 캐릭터만 꺼낸다
    private Map<String, Object> listItemOf(Long characterId) throws Exception {
        String body = getAs("/characters").andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        List<Map<String, Object>> items = JsonPath.parse(body).read("$[?(@.id == '" + characterId + "')]");
        assertThat(items).hasSize(1);
        return items.get(0);
    }

    // ===== 상세 조회 =====

    @Test
    void detail_returnsGalleryInOrder_profileIsFirst_andBackground() throws Exception {
        Long characterId = newCharacter();
        String second = givenImage(characterId, "GALLERY", 1);
        String first = givenImage(characterId, "GALLERY", 0);
        String background = givenImage(characterId, "BACKGROUND", 0);

        getAs("/characters/" + characterId)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.profileImageUrl").value(url(first)))
                .andExpect(jsonPath("$.backgroundImageUrl").value(url(background)))
                .andExpect(jsonPath("$.galleryImages.length()").value(2))   // 배경은 갤러리에 섞이지 않는다
                .andExpect(jsonPath("$.galleryImages[0].id").value(String.valueOf(imageIdOf(first))))
                .andExpect(jsonPath("$.galleryImages[0].imageUrl").value(url(first)))
                .andExpect(jsonPath("$.galleryImages[0].sortOrder").value(0))
                .andExpect(jsonPath("$.galleryImages[1].imageUrl").value(url(second)))
                .andExpect(jsonPath("$.galleryImages[1].sortOrder").value(1))
                .andExpect(jsonPath("$.galleryImages[0].label").doesNotExist())
                .andExpect(jsonPath("$.galleryImages[0].width").doesNotExist());
    }

    @Test
    void detail_sameSortOrder_isOrderedById() throws Exception {
        Long characterId = newCharacter();
        String older = givenImage(characterId, "GALLERY", 0);
        String newer = givenImage(characterId, "GALLERY", 0);

        getAs("/characters/" + characterId)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.profileImageUrl").value(url(older)))
                .andExpect(jsonPath("$.galleryImages[0].imageUrl").value(url(older)))
                .andExpect(jsonPath("$.galleryImages[1].imageUrl").value(url(newer)));
    }

    @Test
    void detail_noImages_returnsNullsAndEmptyGallery() throws Exception {
        Long characterId = newCharacter();

        getAs("/characters/" + characterId)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.profileImageUrl").isEmpty())
                .andExpect(jsonPath("$.backgroundImageUrl").isEmpty())
                .andExpect(jsonPath("$.galleryImages").isArray())
                .andExpect(jsonPath("$.galleryImages.length()").value(0));
    }

    @Test
    void detail_backgroundOnly_profileIsNull() throws Exception {
        Long characterId = newCharacter();
        String background = givenImage(characterId, "BACKGROUND", 0);

        getAs("/characters/" + characterId)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.profileImageUrl").isEmpty())
                .andExpect(jsonPath("$.backgroundImageUrl").value(url(background)))
                .andExpect(jsonPath("$.galleryImages.length()").value(0));
    }

    @Test
    void detail_unknownCharacter_returns_404() throws Exception {
        getAs("/characters/999999999")
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("NOT_FOUND"));
    }

    // ===== 목록 조회 =====

    @Test
    void list_hasSameImagesAsDetail_perCharacter() throws Exception {
        Long withImages = newCharacter();
        String second = givenImage(withImages, "GALLERY", 1);
        String first = givenImage(withImages, "GALLERY", 0);
        String background = givenImage(withImages, "BACKGROUND", 0);
        Long withoutImages = newCharacter();

        Map<String, Object> item = listItemOf(withImages);
        assertThat(item.get("profileImageUrl")).isEqualTo(url(first));
        assertThat(item.get("backgroundImageUrl")).isEqualTo(url(background));
        List<Map<String, Object>> gallery = JsonPath.parse(item).read("$.galleryImages");
        assertThat(gallery).extracting(image -> image.get("imageUrl")).containsExactly(url(first), url(second));
        assertThat(gallery).extracting(image -> image.get("id"))
                .containsExactly(String.valueOf(imageIdOf(first)), String.valueOf(imageIdOf(second)));

        // 다른 캐릭터의 사진이 섞이지 않는다
        Map<String, Object> empty = listItemOf(withoutImages);
        assertThat(empty.get("profileImageUrl")).isNull();
        assertThat(empty.get("backgroundImageUrl")).isNull();
        assertThat((List<?>) empty.get("galleryImages")).isEmpty();
    }

    // ===== 이미지 조회 (CharacterImageAccessPolicy) =====

    @Test
    void imageView_registeredGalleryAndBackground_returns_200_toAnyMember() throws Exception {
        Long characterId = newCharacter();
        String gallery = givenStoredImage(characterId, "GALLERY");
        String background = givenStoredImage(characterId, "BACKGROUND");

        getAs("/images/" + gallery).andExpect(status().isOk()).andExpect(content().bytes(PNG));
        getAs("/images/" + background).andExpect(status().isOk()).andExpect(content().bytes(PNG));
    }

    @Test
    void imageView_keyNotInDb_returns_404() throws Exception {
        Long characterId = newCharacter();
        // 저장소에는 파일이 있지만 DB에 등록되지 않은 키 (예: 관리자가 지운 사진)
        String key = "characters/" + characterId + "/gallery/deleted1.png";
        imageStorage.upload(key, ImageFileValidator.validate(PNG));

        getAs("/images/" + key)
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("NOT_FOUND"));
    }

    @Test
    void imageView_afterRowDeleted_returns_404() throws Exception {
        Long characterId = newCharacter();
        String key = givenStoredImage(characterId, "GALLERY");
        jdbcTemplate.update("DELETE FROM character_images WHERE image_key = ?", key);

        getAs("/images/" + key).andExpect(status().isNotFound());
    }

    @Test
    void imageView_withoutToken_returns_401() throws Exception {
        Long characterId = newCharacter();
        String key = givenStoredImage(characterId, "GALLERY");

        mockMvc.perform(get("/images/" + key))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("UNAUTHORIZED"));
    }
}
