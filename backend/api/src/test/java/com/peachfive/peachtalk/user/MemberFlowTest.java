package com.peachfive.peachtalk.user;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import com.peachfive.peachtalk.user.entity.MemberStatus;
import com.peachfive.peachtalk.user.repository.MemberRepository;
import com.peachfive.peachtalk.user.service.RefreshTokenService;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

// 회원 흐름을 처음부터 끝까지 한 번에 확인한다: 가입 → 로그인 → 내 정보 조회 → 수정 → 다시 로그인
// 각 API를 따로 확인하는 테스트(AuthSignupTest 등)와 달리, 앞 단계의 응답(토큰)을 다음 단계에 그대로 쓴다
// @Transactional: DB는 롤백된다. Redis의 Refresh Token은 @AfterEach에서 지운다
@SpringBootTest
@AutoConfigureMockMvc
@Transactional
class MemberFlowTest {

    private static final String PASSWORD = "peach1234";
    private static final byte[] PNG = {(byte) 0x89, 'P', 'N', 'G', '\r', '\n', 0x1A, '\n', 1, 2, 3};

    @Autowired private MockMvc mockMvc;
    @Autowired private MemberRepository memberRepository;
    @Autowired private RefreshTokenService refreshTokenService;

    private final String suffix = UUID.randomUUID().toString().substring(0, 8);
    private final String email = "flow-" + suffix + "@example.com";
    private final String nickname = "f" + suffix;

    @AfterEach
    void cleanUpRefreshTokens() {
        memberRepository.findByEmailIgnoreCaseAndStatusNot(email, MemberStatus.WITHDRAWN)
                .ifPresent(member -> refreshTokenService.deleteAll(member.getId()));
    }

    private static MockMultipartFile json(String name, String json) {
        return new MockMultipartFile(name, "", MediaType.APPLICATION_JSON_VALUE, json.getBytes(StandardCharsets.UTF_8));
    }

    private String login() throws Exception {
        String body = mockMvc.perform(post("/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"email": "%s", "password": "%s"}
                                """.formatted(email, PASSWORD)))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        return JsonPath.read(body, "$.tokens.accessToken");
    }

    @Test
    void signup_login_getMe_update_login() throws Exception {
        // 1) 가입 (프로필 사진 포함)
        mockMvc.perform(multipart("/auth/signup")
                        .file(json("request", """
                                {
                                  "email": "%s",
                                  "password": "%s",
                                  "nickname": "%s",
                                  "birthday": "2001-03-14",
                                  "statusMessage": "처음 왔어요",
                                  "agreements": [
                                    {"termsType": "TERMS_OF_SERVICE", "version": "2026-10-01", "agreed": true},
                                    {"termsType": "PRIVACY_POLICY", "version": "2026-10-01", "agreed": true}
                                  ]
                                }
                                """.formatted(email, PASSWORD, nickname)))
                        .file(new MockMultipartFile("profileImage", "me.png", MediaType.IMAGE_PNG_VALUE, PNG)))
                .andExpect(status().isOk());

        // 2) 가입한 계정으로 로그인 (가입 응답의 토큰이 아니라 새로 받은 토큰을 쓴다)
        String accessToken = login();

        // 3) 로그인 토큰으로 내 정보 조회 → 가입 때 넣은 값이 그대로 나온다
        String profileUrl = JsonPath.read(mockMvc.perform(get("/members/me")
                                .header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken))
                        .andExpect(status().isOk())
                        .andExpect(jsonPath("$.email").value(email))
                        .andExpect(jsonPath("$.nickname").value(nickname))
                        .andExpect(jsonPath("$.birthday").value("2001-03-14"))
                        .andExpect(jsonPath("$.statusMessage").value("처음 왔어요"))
                        .andExpect(jsonPath("$.planCode").value("FREE"))
                        .andExpect(jsonPath("$.profileImageUrl").isNotEmpty())
                        .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8),
                "$.profileImageUrl");

        // 4) 내 정보 수정 (닉네임 변경, 생일은 보내도 무시)
        String newNickname = "g" + suffix;
        mockMvc.perform(multipart(HttpMethod.PATCH, "/members/me")
                        .file(json("request", """
                                {"nickname": "%s", "birthday": "1999-12-31"}
                                """.formatted(newNickname)))
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.nickname").value(newNickname))
                .andExpect(jsonPath("$.birthday").value("2001-03-14"))
                .andExpect(jsonPath("$.profileImageUrl").value(profileUrl));

        // 5) 다시 로그인 → 바뀐 닉네임과 프로필 사진 주소가 로그인 응답에 나온다
        mockMvc.perform(post("/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"email": "%s", "password": "%s"}
                                """.formatted(email, PASSWORD)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.member.nickname").value(newNickname))
                .andExpect(jsonPath("$.member.profileImageUrl").value(profileUrl));
    }
}
