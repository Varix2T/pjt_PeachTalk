package com.peachfive.peachtalk.user;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.matchesPattern;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.peachfive.peachtalk.common.storage.FakeImageStorage;
import com.peachfive.peachtalk.common.storage.ImageFileValidator;
import com.peachfive.peachtalk.common.security.JwtProvider;
import com.peachfive.peachtalk.subscription.entity.Subscription;
import com.peachfive.peachtalk.subscription.repository.SubscriptionRepository;
import com.peachfive.peachtalk.user.entity.Member;
import com.peachfive.peachtalk.user.entity.MemberImageType;
import com.peachfive.peachtalk.user.repository.MemberRepository;
import jakarta.persistence.EntityManager;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.transaction.TestTransaction;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockMultipartHttpServletRequestBuilder;
import org.springframework.transaction.annotation.Transactional;

// 내 정보 수정 API(AUTH-6)의 프로필·배경 이미지 처리를 실제 앱 설정·로컬 DB·가짜 저장소로 확인한다
// @Transactional: 테스트마다 끝나면 DB는 롤백된다
// 옛 파일 삭제는 "커밋된 뒤"에 일어나므로, 그 테스트만 TestTransaction으로 직접 커밋하고 @AfterEach에서 지운다
@SpringBootTest
@AutoConfigureMockMvc
@Transactional
class MemberImageUpdateTest {

    // 이미지 주소 = 이미지 조회 API 주소 + 키 (S15P31C109-207)
    private static final String BASE_URL = "http://localhost:8080/api/images/";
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

    private Member member;
    private String accessToken;
    private boolean committed;

    @BeforeEach
    void createMember() {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        member = memberRepository.saveAndFlush(new Member("image-" + suffix + "@example.com",
                "hashed", "i" + suffix, LocalDate.of(2001, 3, 14), null));
        subscriptionRepository.saveAndFlush(Subscription.free(member.getId()));
        accessToken = jwtProvider.createAccessToken(member.getId(), member.getRole().name());
    }

    // 직접 커밋한 테스트는 롤백되지 않으므로 만든 데이터를 지운다 (subscriptions는 ON DELETE CASCADE가 없어 먼저 지운다)
    @AfterEach
    void cleanUpCommittedData() {
        if (committed) {
            jdbcTemplate.update("DELETE FROM subscriptions WHERE member_id = ?", member.getId());
            jdbcTemplate.update("DELETE FROM members WHERE id = ?", member.getId());
        }
    }

    // ===== 도우미 =====

    private static MockMultipartFile requestPart(String json) {
        return new MockMultipartFile("request", "", MediaType.APPLICATION_JSON_VALUE,
                json.getBytes(StandardCharsets.UTF_8));
    }

    private static MockMultipartFile profile(byte[] content) {
        return new MockMultipartFile("profileImage", "profile", MediaType.IMAGE_PNG_VALUE, content);
    }

    private static MockMultipartFile background(byte[] content) {
        return new MockMultipartFile("backgroundImage", "background", MediaType.IMAGE_JPEG_VALUE, content);
    }

    private ResultActions update(MockMultipartFile... parts) throws Exception {
        MockMultipartHttpServletRequestBuilder builder = multipart(HttpMethod.PATCH, "/members/me");
        for (MockMultipartFile part : parts) {
            builder.file(part);
        }
        return mockMvc.perform(builder.header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken));
    }

    private Member reload() {
        entityManager.clear();
        return memberRepository.findById(member.getId()).orElseThrow();
    }

    // 이미 이미지가 있는 상태를 만든다 (가짜 저장소에 파일 + DB에 키)
    private String givenImage(MemberImageType type) {
        String key = type.newKey(member.getId(), "png");
        imageStorage.upload(key, ImageFileValidator.validate(PNG));
        member.changeImageKey(type, key);
        memberRepository.saveAndFlush(member);
        return key;
    }

    private void commit() {
        committed = true;
        TestTransaction.flagForCommit();
        TestTransaction.end();
    }

    // ===== 등록 =====

    @Test
    void upload_profileImage_storesFile_andReturnsUrl() throws Exception {
        update(profile(PNG))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.profileImageUrl",
                        matchesPattern(BASE_URL + "members/" + member.getId() + "/profile-[0-9a-f]{8}\\.png")))
                .andExpect(jsonPath("$.backgroundImageUrl").isEmpty());

        String key = reload().getProfileImageKey();
        assertThat(key).isNotNull();
        assertThat(imageStorage.contains(key)).isTrue();
    }

    @Test
    void upload_backgroundImage_storesFile_andReturnsUrl() throws Exception {
        update(background(JPEG))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.backgroundImageUrl",
                        matchesPattern(BASE_URL + "members/" + member.getId() + "/background-[0-9a-f]{8}\\.jpg")));

        assertThat(imageStorage.contains(reload().getBackgroundImageKey())).isTrue();
    }

    @Test
    void upload_withTextFields_changesBoth() throws Exception {
        update(requestPart("{\"statusMessage\": \"사진도 바꿨어요\"}"), profile(PNG))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.statusMessage").value("사진도 바꿨어요"))
                .andExpect(jsonPath("$.profileImageUrl").isNotEmpty());
    }

    @Test
    void uploadedImage_isShownInGetMe() throws Exception {
        update(profile(PNG)).andExpect(status().isOk());
        String key = reload().getProfileImageKey();

        mockMvc.perform(get("/members/me").header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.profileImageUrl").value(BASE_URL + key));
    }

    @Test
    void emptyFilePart_isTreatedAsNotSent() throws Exception {
        String oldKey = givenImage(MemberImageType.PROFILE);

        update(profile(new byte[0]))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.profileImageUrl").value(BASE_URL + oldKey));
    }

    // ===== 교체·삭제 (커밋 후 옛 파일 정리) =====

    @Test
    void replace_profileImage_deletesOldFile_afterCommit() throws Exception {
        String oldKey = givenImage(MemberImageType.PROFILE);

        update(profile(JPEG)).andExpect(status().isOk());
        String newKey = reload().getProfileImageKey();
        assertThat(newKey).isNotEqualTo(oldKey).endsWith(".jpg");
        // 커밋 전에는 옛 파일이 남아 있다 (저장이 실패하면 옛 이미지를 계속 써야 하므로)
        assertThat(imageStorage.contains(oldKey)).isTrue();

        commit();

        assertThat(imageStorage.contains(oldKey)).isFalse();
        assertThat(imageStorage.contains(newKey)).isTrue();
        imageStorage.delete(newKey);
    }

    @Test
    void remove_backgroundImage_clearsKey_andDeletesFile_afterCommit() throws Exception {
        String oldKey = givenImage(MemberImageType.BACKGROUND);

        update(requestPart("{\"removeBackgroundImage\": true}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.backgroundImageUrl").isEmpty());
        assertThat(reload().getBackgroundImageKey()).isNull();

        commit();

        assertThat(imageStorage.contains(oldKey)).isFalse();
    }

    @Test
    void remove_whenNoImage_isOk() throws Exception {
        update(requestPart("{\"removeProfileImage\": true}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.profileImageUrl").isEmpty());
    }

    @Test
    void removeFalse_keepsImage() throws Exception {
        String oldKey = givenImage(MemberImageType.PROFILE);

        update(requestPart("{\"removeProfileImage\": false}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.profileImageUrl").value(BASE_URL + oldKey));
    }

    @Test
    void failedSave_deletesNewlyUploadedFile_onRollback() throws Exception {
        // 업로드 뒤 DB 저장이 실패(롤백)한 경우: 새 파일을 지우고 옛 파일은 남긴다
        String oldKey = givenImage(MemberImageType.PROFILE);
        update(profile(JPEG)).andExpect(status().isOk());
        String newKey = reload().getProfileImageKey();

        TestTransaction.flagForRollback();
        TestTransaction.end();

        assertThat(imageStorage.contains(newKey)).isFalse();
        assertThat(imageStorage.contains(oldKey)).isTrue();
        imageStorage.delete(oldKey);
    }

    // ===== 거부 =====

    @Test
    void newFileAndRemoveTogether_returns_400_andUploadsNothing() throws Exception {
        String oldKey = givenImage(MemberImageType.PROFILE);

        update(requestPart("{\"removeProfileImage\": true}"), profile(JPEG))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.message").value("프로필 사진 변경과 삭제를 함께 요청할 수 없습니다."));

        assertThat(reload().getProfileImageKey()).isEqualTo(oldKey);
    }

    @Test
    void notAllowedType_returns_422_andChangesNothing() throws Exception {
        // 파일 검사가 다른 변경보다 먼저라서, 함께 보낸 상태 메시지도 바뀌지 않는다
        update(requestPart("{\"statusMessage\": \"바뀌면 안 됨\"}"), profile(GIF))
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("INVALID_FILE_TYPE"))
                .andExpect(jsonPath("$.message").value("허용되지 않는 파일 형식입니다."));

        Member reloaded = reload();
        assertThat(reloaded.getStatusMessage()).isNull();
        assertThat(reloaded.getProfileImageKey()).isNull();
    }

    @Test
    void duplicateNickname_withImage_returns_409_andUploadsNothing() throws Exception {
        Member other = memberRepository.saveAndFlush(new Member("image-other-" + UUID.randomUUID() + "@example.com",
                "hashed", "x" + UUID.randomUUID().toString().substring(0, 8), LocalDate.of(2001, 3, 14), null));

        update(requestPart("{\"nickname\": \"%s\"}".formatted(other.getNickname())), profile(PNG))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("NICKNAME_ALREADY_EXISTS"));

        assertThat(reload().getProfileImageKey()).isNull();
    }
}
