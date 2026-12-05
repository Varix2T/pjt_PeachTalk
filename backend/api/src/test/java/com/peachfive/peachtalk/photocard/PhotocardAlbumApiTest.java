package com.peachfive.peachtalk.photocard;

import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.nullValue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.peachfive.peachtalk.character.entity.Character;
import com.peachfive.peachtalk.character.repository.CharacterRepository;
import com.peachfive.peachtalk.chat.dto.AiChatResponse;
import com.peachfive.peachtalk.chat.dto.AiChatResponse.Answer;
import com.peachfive.peachtalk.chat.service.AiClient;
import com.peachfive.peachtalk.common.security.JwtProvider;
import com.peachfive.peachtalk.common.storage.FakeImageStorage;
import com.peachfive.peachtalk.common.storage.ImageFileValidator;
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
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.annotation.Transactional;

// 사용자 사진첩 (S15P31C109-380). 실제 앱 설정·로컬 DB·가짜 저장소로 확인한다
// - GET /api/photocards/me
// - GET /api/images/photocards/... (PhotocardImageAccessPolicy: 얻은 카드만)
// - 메시지 전송 응답의 acquiredPhotocard
// 캐릭터는 테스트마다 새로 만들어 기존 캐릭터의 포토카드와 섞이지 않게 한다
// @Transactional: 테스트마다 끝나면 DB는 롤백된다
@SpringBootTest
@AutoConfigureMockMvc
@Transactional
class PhotocardAlbumApiTest {

    private static final byte[] PNG = {(byte) 0x89, 'P', 'N', 'G', '\r', '\n', 0x1A, '\n', 1, 2, 3};

    @Autowired private MockMvc mockMvc;
    @Autowired private MemberRepository memberRepository;
    @Autowired private CharacterRepository characterRepository;
    @Autowired private JdbcTemplate jdbcTemplate;
    @Autowired private JwtProvider jwtProvider;
    @Autowired private FakeImageStorage imageStorage;
    @MockitoBean private AiClient aiClient;

    private Member member;
    private String accessToken;
    private Long characterId;

    @BeforeEach
    void setUp() {
        member = newMember("album");
        accessToken = jwtProvider.createAccessToken(member.getId(), member.getRole().name());
        characterId = newCharacter();
    }

    // ===== 도우미 =====

    private Member newMember(String prefix) {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        return memberRepository.saveAndFlush(new Member(prefix + "-" + suffix + "@example.com",
                "hashed", "p" + suffix, LocalDate.of(2001, 3, 14), null));
    }

    private Long newCharacter() {
        Long groupId = jdbcTemplate.queryForObject("SELECT id FROM character_groups ORDER BY id LIMIT 1", Long.class);
        String code = "card-" + UUID.randomUUID().toString().substring(0, 8);
        Character character = characterRepository.saveAndFlush(Character.create(groupId, code, "루미", "LUMI",
                "별을 좋아하는 루미예요.", "다른 세계에서 온 가수.", "안녕, 나는 루미야!", null,
                "#7A5CFF", "#EFEAFF", "이름: 루미", null, 2, 6));
        return character.getId();
    }

    // 포토카드를 등록한 상태를 만든다. 관리자 등록 API(381)가 아직 없어 SQL로 넣는다
    private String givenCard(Long ofCharacterId, String gradeCode) {
        String key = "photocards/" + ofCharacterId + "/" + UUID.randomUUID().toString().substring(0, 8) + ".png";
        jdbcTemplate.update("INSERT INTO photocards (character_id, grade_code, image_key) VALUES (?, ?, ?)",
                ofCharacterId, gradeCode, key);
        return key;
    }

    private Long cardIdOf(String key) {
        return jdbcTemplate.queryForObject("SELECT id FROM photocards WHERE image_key = ?", Long.class, key);
    }

    // 회원이 카드를 얻은 상태를 만든다. minutesAgo: 몇 분 전에 얻었는지
    private void givenOwned(Long memberId, String key, int minutesAgo) {
        jdbcTemplate.update("INSERT INTO member_photocards (member_id, photocard_id, acquired_at) "
                + "VALUES (?, ?, now() - make_interval(mins => ?))", memberId, cardIdOf(key), minutesAgo);
    }

    private ResultActions getAs(String path) throws Exception {
        return mockMvc.perform(get(path).header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken));
    }

    private ResultActions send(String text) throws Exception {
        return mockMvc.perform(post("/chats/{characterId}/messages", characterId)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"text": "%s", "clientMessageId": "%s"}
                        """.formatted(text, UUID.randomUUID())));
    }

    // ===== 사진첩 조회 =====

    @Test
    void album_withoutCards_returnsEmptyList() throws Exception {
        getAs("/photocards/me")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(0)));
    }

    @Test
    void album_returnsOwnedCards_newestFirst() throws Exception {
        String older = givenCard(characterId, "COMMON");
        String newer = givenCard(characterId, "LEGENDARY");
        givenCard(characterId, "RARE"); // 아직 얻지 못한 카드
        givenOwned(member.getId(), older, 10);
        givenOwned(member.getId(), newer, 1);

        getAs("/photocards/me")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(2)))
                .andExpect(jsonPath("$[0].id").value(String.valueOf(cardIdOf(newer))))
                .andExpect(jsonPath("$[0].characterId").value(String.valueOf(characterId)))
                .andExpect(jsonPath("$[0].gradeCode").value("LEGENDARY"))
                .andExpect(jsonPath("$[0].gradeName").value("전설"))
                .andExpect(jsonPath("$[0].imageUrl").value(imageStorage.toUrl(newer)))
                .andExpect(jsonPath("$[0].acquiredAt").exists())
                .andExpect(jsonPath("$[1].id").value(String.valueOf(cardIdOf(older))))
                .andExpect(jsonPath("$[1].gradeName").value("일반"));
    }

    @Test
    void album_characterIdFilter_returnsOnlyThatCharacter() throws Exception {
        Long otherCharacterId = newCharacter();
        String mine = givenCard(characterId, "COMMON");
        String others = givenCard(otherCharacterId, "COMMON");
        givenOwned(member.getId(), mine, 2);
        givenOwned(member.getId(), others, 1);

        getAs("/photocards/me?characterId=" + otherCharacterId)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(1)))
                .andExpect(jsonPath("$[0].id").value(String.valueOf(cardIdOf(others))));
    }

    @Test
    void album_doesNotShowOtherMembersCards() throws Exception {
        String key = givenCard(characterId, "COMMON");
        givenOwned(newMember("other").getId(), key, 1);

        getAs("/photocards/me")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(0)));
    }

    @Test
    void album_withoutToken_is401() throws Exception {
        mockMvc.perform(get("/photocards/me")).andExpect(status().isUnauthorized());
    }

    // ===== 이미지 조회 권한 =====

    @Test
    void image_ownedCard_isReadable() throws Exception {
        String key = givenCard(characterId, "COMMON");
        imageStorage.upload(key, ImageFileValidator.validate(PNG));
        givenOwned(member.getId(), key, 1);

        getAs("/images/" + key)
                .andExpect(status().isOk())
                .andExpect(content().bytes(PNG));
    }

    // 파일이 있어도 얻지 못한 카드는 볼 수 없다 (있는지조차 알려 주지 않는다)
    @Test
    void image_notOwnedCard_is404() throws Exception {
        String key = givenCard(characterId, "COMMON");
        imageStorage.upload(key, ImageFileValidator.validate(PNG));
        givenOwned(newMember("other").getId(), key, 1);

        getAs("/images/" + key).andExpect(status().isNotFound());
    }

    // ===== 메시지 전송 응답 =====

    @Test
    void sendMessage_fiftiethAnswer_includesAcquiredPhotocard() throws Exception {
        given(aiClient.chat(any()))
                .willReturn(new AiChatResponse(AiChatResponse.ANSWER, new Answer("가짜 답변", "neutral"), null));
        String key = givenCard(characterId, "RARE");
        jdbcTemplate.update("INSERT INTO photocard_grade_rates (character_id, grade_code, rate_percent) "
                + "VALUES (?, 'RARE', 100)", characterId);
        // 이미 49번 대화한 상태
        jdbcTemplate.update("INSERT INTO photocard_progress (member_id, character_id, message_count) "
                + "VALUES (?, ?, 49)", member.getId(), characterId);

        send("오십 번째")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.acquiredPhotocard.id").value(String.valueOf(cardIdOf(key))))
                .andExpect(jsonPath("$.acquiredPhotocard.gradeCode").value("RARE"))
                .andExpect(jsonPath("$.acquiredPhotocard.gradeName").value("희귀"))
                .andExpect(jsonPath("$.acquiredPhotocard.imageUrl").value(imageStorage.toUrl(key)));

        // 얻은 카드는 사진첩에 바로 보인다
        getAs("/photocards/me").andExpect(jsonPath("$", hasSize(1)));

        // 다음 대화에는 담기지 않는다
        send("오십한 번째")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.acquiredPhotocard").value(nullValue()));
    }
}
