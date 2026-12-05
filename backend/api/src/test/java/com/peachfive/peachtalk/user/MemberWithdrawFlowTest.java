package com.peachfive.peachtalk.user;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import com.peachfive.peachtalk.common.storage.FakeImageStorage;
import com.peachfive.peachtalk.user.entity.Member;
import com.peachfive.peachtalk.user.repository.MemberRepository;
import com.peachfive.peachtalk.user.service.FakeAiMemberEventClient;
import com.peachfive.peachtalk.user.service.RefreshTokenService;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

// 탈퇴 흐름을 처음부터 끝까지 확인한다: 가입(사진 포함) → 로그인 → 탈퇴 → 로그인 실패 → 같은 이메일·닉네임으로 재가입
// 탈퇴의 커밋 후 정리(사진·토큰·AI 알림)까지 실제처럼 보려고 테스트 트랜잭션을 쓰지 않는다 (API마다 실제로 커밋됨)
// → 만든 회원은 @AfterEach에서 직접 지운다
@SpringBootTest
@AutoConfigureMockMvc
class MemberWithdrawFlowTest {

    private static final String PASSWORD = "peach1234";
    private static final byte[] PNG = {(byte) 0x89, 'P', 'N', 'G', '\r', '\n', 0x1A, '\n', 1, 2, 3};

    @Autowired private MockMvc mockMvc;
    @Autowired private MemberRepository memberRepository;
    @Autowired private RefreshTokenService refreshTokenService;
    @Autowired private StringRedisTemplate redisTemplate;
    @Autowired private FakeImageStorage imageStorage;
    @Autowired private FakeAiMemberEventClient aiMemberEventClient;
    @Autowired private JdbcTemplate jdbcTemplate;

    private final String suffix = UUID.randomUUID().toString().substring(0, 8);
    private final String email = "withdraw-flow-" + suffix + "@example.com";
    private final String nickname = "x" + suffix;
    private final List<Long> createdMemberIds = new ArrayList<>();

    // 탈퇴한 회원·재가입한 회원을 모두 지운다 (FK 순서: 약관 동의·구독 → 회원)
    @AfterEach
    void cleanUp() {
        for (Long memberId : createdMemberIds) {
            refreshTokenService.deleteAll(memberId);
            memberRepository.findById(memberId).ifPresent(this::deleteImages);
            jdbcTemplate.update("DELETE FROM member_consents WHERE member_id = ?", memberId);
            jdbcTemplate.update("DELETE FROM subscriptions WHERE member_id = ?", memberId);
            jdbcTemplate.update("DELETE FROM members WHERE id = ?", memberId);
        }
    }

    private void deleteImages(Member member) {
        if (member.getProfileImageKey() != null) {
            imageStorage.delete(member.getProfileImageKey());
        }
        if (member.getBackgroundImageKey() != null) {
            imageStorage.delete(member.getBackgroundImageKey());
        }
    }

    // ===== 도우미 =====

    private ResultActions signup() throws Exception {
        String json = """
                {
                  "email": "%s",
                  "password": "%s",
                  "nickname": "%s",
                  "birthday": "2001-03-14",
                  "agreements": [
                    {"termsType": "TERMS_OF_SERVICE", "version": "2026-10-01", "agreed": true},
                    {"termsType": "PRIVACY_POLICY", "version": "2026-10-01", "agreed": true}
                  ]
                }
                """.formatted(email, PASSWORD, nickname);
        return mockMvc.perform(multipart("/auth/signup")
                .file(new MockMultipartFile("request", "", MediaType.APPLICATION_JSON_VALUE,
                        json.getBytes(StandardCharsets.UTF_8)))
                .file(new MockMultipartFile("profileImage", "me.png", MediaType.IMAGE_PNG_VALUE, PNG))
                .file(new MockMultipartFile("backgroundImage", "bg.png", MediaType.IMAGE_PNG_VALUE, PNG)));
    }

    private ResultActions login() throws Exception {
        return mockMvc.perform(post("/auth/login")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"email": "%s", "password": "%s"}
                        """.formatted(email, PASSWORD)));
    }

    private static String read(ResultActions result, String path) throws Exception {
        return JsonPath.read(result.andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8), path)
                .toString();
    }

    private long refreshTokenCount(Long memberId) {
        return redisTemplate.keys("refresh:" + memberId + ":*").size();
    }

    @Test
    void signup_login_withdraw_cannotLogin_signupAgainWithSameEmailAndNickname() throws Exception {
        // 1) 사진 두 장과 함께 가입 → 가입 응답에도 토큰이 있어 기기 2대로 로그인한 상태가 된다
        ResultActions signedUp = signup().andExpect(status().isOk());
        Long memberId = Long.valueOf(read(signedUp, "$.member.memberId"));
        createdMemberIds.add(memberId);
        Member member = memberRepository.findById(memberId).orElseThrow();
        String profileKey = member.getProfileImageKey();
        String backgroundKey = member.getBackgroundImageKey();
        assertThat(imageStorage.contains(profileKey)).isTrue();
        assertThat(imageStorage.contains(backgroundKey)).isTrue();

        // 2) 다른 기기에서 로그인
        String accessToken = read(login().andExpect(status().isOk()), "$.tokens.accessToken");
        assertThat(refreshTokenCount(memberId)).isEqualTo(2);

        // 3) 탈퇴 → 사진·모든 기기의 Refresh Token이 지워지고 AI 서비스에 알림이 간다
        mockMvc.perform(post("/members/me/withdrawal")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"password": "%s", "reason": "잠시 쉬려고요"}
                                """.formatted(PASSWORD)))
                .andExpect(status().isNoContent());
        assertThat(imageStorage.contains(profileKey)).isFalse();
        assertThat(imageStorage.contains(backgroundKey)).isFalse();
        assertThat(refreshTokenCount(memberId)).isZero();
        assertThat(aiMemberEventClient.wasNotifiedWithdrawn(memberId)).isTrue();

        // 4) 같은 계정으로 로그인할 수 없다
        login().andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("INVALID_CREDENTIALS"));

        // 5) 같은 이메일·닉네임으로 바로 다시 가입할 수 있다 → 새 회원 ID, Free 플랜, 이전 사유 등은 이어지지 않는다
        ResultActions signedUpAgain = signup().andExpect(status().isOk())
                .andExpect(jsonPath("$.member.email").value(email))
                .andExpect(jsonPath("$.member.nickname").value(nickname))
                .andExpect(jsonPath("$.member.planCode").value("FREE"));
        Long newMemberId = Long.valueOf(read(signedUpAgain, "$.member.memberId"));
        createdMemberIds.add(newMemberId);
        assertThat(newMemberId).isNotEqualTo(memberId);

        // 6) 이제 로그인하면 새 계정으로 들어간다. 탈퇴한 행은 DB에 그대로 남아 있다
        login().andExpect(status().isOk())
                .andExpect(jsonPath("$.member.memberId").value(newMemberId));
        assertThat(memberRepository.findById(memberId).orElseThrow().isWithdrawn()).isTrue();
    }
}
