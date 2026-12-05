package com.peachfive.peachtalk.common.controller;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.peachfive.peachtalk.common.security.JwtProvider;
import com.peachfive.peachtalk.common.storage.FakeImageStorage;
import com.peachfive.peachtalk.common.storage.ImageFileValidator;
import com.peachfive.peachtalk.user.entity.Member;
import com.peachfive.peachtalk.user.entity.MemberImageType;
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
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.annotation.Transactional;

// COMMON-1 비공개 이미지 조회 (S15P31C109-207). 실제 앱 설정·로컬 DB·가짜 저장소로 확인한다
// 본인의 지금 이미지만 200, 그 밖에는 이유와 상관없이 404. 로그인·회원 상태는 다른 회원 API와 같은 기준
// @Transactional: 테스트마다 끝나면 DB는 롤백된다
@SpringBootTest
@AutoConfigureMockMvc
@Transactional
class ImageControllerTest {

    private static final byte[] PNG = {(byte) 0x89, 'P', 'N', 'G', '\r', '\n', 0x1A, '\n', 1, 2, 3};
    private static final byte[] JPEG = {(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xE0, 4, 5, 6};

    @Autowired private MockMvc mockMvc;
    @Autowired private MemberRepository memberRepository;
    @Autowired private JdbcTemplate jdbcTemplate;
    @Autowired private JwtProvider jwtProvider;
    @Autowired private EntityManager entityManager;
    @Autowired private FakeImageStorage imageStorage;

    private Member member;
    private String accessToken;

    @BeforeEach
    void createMember() {
        member = newMember();
        accessToken = jwtProvider.createAccessToken(member.getId(), member.getRole().name());
    }

    // ===== 도우미 =====

    private Member newMember() {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        return memberRepository.saveAndFlush(new Member("view-" + suffix + "@example.com",
                "hashed", "v" + suffix, LocalDate.of(2001, 3, 14), null));
    }

    // 이미지가 있는 상태를 만든다 (가짜 저장소에 파일 + DB에 키)
    private String givenImage(Member owner, MemberImageType type, byte[] content) {
        String extension = content == PNG ? "png" : "jpg";
        String key = type.newKey(owner.getId(), extension);
        imageStorage.upload(key, ImageFileValidator.validate(content));
        owner.changeImageKey(type, key);
        memberRepository.saveAndFlush(owner);
        return key;
    }

    private ResultActions view(String key) throws Exception {
        return mockMvc.perform(get("/images/" + key).header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken));
    }

    private void expectNotFound(String key) throws Exception {
        view(key).andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("NOT_FOUND"));
    }

    // 회원 상태를 DB에서 직접 바꾼다. JPA가 기억해 둔 옛 상태를 비워야 새 상태를 읽는다
    private void changeStatus(String sql) {
        jdbcTemplate.update(sql, member.getId());
        entityManager.clear();
    }

    // ===== 성공 =====

    @Test
    void ownProfile_returnsImageWithTypeLengthAndPrivateCache() throws Exception {
        String key = givenImage(member, MemberImageType.PROFILE, PNG);

        view(key).andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.CONTENT_TYPE, "image/png"))
                .andExpect(header().longValue(HttpHeaders.CONTENT_LENGTH, PNG.length))
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "private, max-age=31536000, immutable"))
                .andExpect(content().bytes(PNG));
    }

    @Test
    void ownBackground_returnsImage() throws Exception {
        String key = givenImage(member, MemberImageType.BACKGROUND, JPEG);

        view(key).andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.CONTENT_TYPE, "image/jpeg"))
                .andExpect(content().bytes(JPEG));
    }

    // ===== 404: 볼 수 없는 이미지 =====

    @Test
    void otherMembersImage_is404() throws Exception {
        String othersKey = givenImage(newMember(), MemberImageType.PROFILE, PNG);

        expectNotFound(othersKey);
    }

    @Test
    void oldKeyAfterChange_is404_evenIfFileStillExists() throws Exception {
        String oldKey = givenImage(member, MemberImageType.PROFILE, PNG);
        givenImage(member, MemberImageType.PROFILE, JPEG);

        expectNotFound(oldKey);
    }

    @Test
    void currentKeyButFileMissing_is404() throws Exception {
        String key = givenImage(member, MemberImageType.PROFILE, PNG);
        imageStorage.delete(key);

        expectNotFound(key);
    }

    @Test
    void pathWithoutAccessPolicy_is404() throws Exception {
        expectNotFound("chat-audio/3/123.wav");
        expectNotFound("characters/1/profile.png");
    }

    @Test
    void malformedKey_is404() throws Exception {
        expectNotFound("members/" + member.getId() + "/profile..png");
        expectNotFound("Members/" + member.getId() + "/profile-7f3a9c2e.png");
        expectNotFound("members");
        expectNotFound("members/" + member.getId() + "/" + "a".repeat(500) + ".png");
    }

    // ===== 로그인·회원 상태 =====

    @Test
    void withoutToken_is401() throws Exception {
        String key = givenImage(member, MemberImageType.PROFILE, PNG);

        mockMvc.perform(get("/images/" + key))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("UNAUTHORIZED"));
    }

    @Test
    void withdrawnMember_is401() throws Exception {
        String key = givenImage(member, MemberImageType.PROFILE, PNG);
        changeStatus("UPDATE members SET status = 'WITHDRAWN', withdrawn_at = now() WHERE id = ?");

        view(key).andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("UNAUTHORIZED"));
    }

    @Test
    void suspendedMember_is403() throws Exception {
        String key = givenImage(member, MemberImageType.PROFILE, PNG);
        changeStatus("UPDATE members SET status = 'SUSPENDED' WHERE id = ?");

        view(key).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("MEMBER_SUSPENDED"));
    }
}
