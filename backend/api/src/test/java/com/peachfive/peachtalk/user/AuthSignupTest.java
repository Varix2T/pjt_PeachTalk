package com.peachfive.peachtalk.user;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.endsWith;
import static org.hamcrest.Matchers.matchesPattern;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import com.peachfive.peachtalk.common.security.JwtProvider;
import com.peachfive.peachtalk.common.security.RefreshTokenClaims;
import com.peachfive.peachtalk.common.storage.FakeImageStorage;
import com.peachfive.peachtalk.user.entity.Member;
import com.peachfive.peachtalk.user.entity.MemberStatus;
import com.peachfive.peachtalk.user.repository.MemberRepository;
import com.peachfive.peachtalk.user.service.RefreshTokenService;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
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
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.annotation.Transactional;

// 회원가입 API(AUTH-1)를 실제 앱 설정·로컬 DB·Redis로 호출해 확인한다
// @Transactional: 테스트마다 끝나면 롤백하므로 DB에 데이터가 남지 않는다
// Redis에는 롤백이 적용되지 않으므로, 가입으로 저장된 Refresh Token은 @AfterEach에서 지운다
@SpringBootTest
@AutoConfigureMockMvc
@Transactional
class AuthSignupTest {

    private static final String PASSWORD = "peach1234";

    // 각 형식의 시그니처 + 아무 데이터 (이미지 검사는 첫 바이트로 형식을 판단한다)
    private static final byte[] PNG = {(byte) 0x89, 'P', 'N', 'G', '\r', '\n', 0x1A, '\n', 1, 2, 3};
    private static final byte[] JPEG = {(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xE0, 1, 2, 3};

    @Autowired private MockMvc mockMvc;
    @Autowired private MemberRepository memberRepository;
    @Autowired private PasswordEncoder passwordEncoder;
    @Autowired private JdbcTemplate jdbcTemplate;
    @Autowired private JwtProvider jwtProvider;
    @Autowired private RefreshTokenService refreshTokenService;
    @Autowired private StringRedisTemplate redisTemplate;
    @Autowired private FakeImageStorage imageStorage;

    // 기존 데이터와 겹치지 않는 이메일·닉네임
    private final String suffix = UUID.randomUUID().toString().substring(0, 8);
    private final String email = "signup-" + suffix + "@example.com";
    private final String nickname = "s" + suffix;

    // @AfterEach는 테스트 트랜잭션이 롤백되기 전에 실행되므로, 이번 테스트에서 가입한 회원을 찾을 수 있다
    @AfterEach
    void cleanUpRefreshTokens() {
        memberRepository.findByEmailIgnoreCaseAndStatusNot(email, MemberStatus.WITHDRAWN)
                .ifPresent(member -> refreshTokenService.deleteAll(member.getId()));
    }

    private static String requestJson(String email, String password, String nickname,
                                      String birthday, String statusMessage, String agreements) {
        return """
                {
                  "email": "%s",
                  "password": "%s",
                  "nickname": "%s",
                  "birthday": "%s",
                  "statusMessage": %s,
                  "agreements": %s
                }
                """.formatted(email, password, nickname, birthday,
                statusMessage == null ? "null" : "\"" + statusMessage + "\"", agreements);
    }

    private static String agreements(boolean serviceAgreed, boolean privacyAgreed) {
        return """
                [
                  {"termsType": "TERMS_OF_SERVICE", "version": "2026-10-01", "agreed": %s},
                  {"termsType": "PRIVACY_POLICY", "version": "2026-10-01", "agreed": %s}
                ]
                """.formatted(serviceAgreed, privacyAgreed);
    }

    private String validJson() {
        return requestJson(email, PASSWORD, nickname, "2001-03-14", "아야 보러 왔어요", agreements(true, true));
    }

    // request 파트는 Content-Type: application/json으로 보낸다 (Notion AUTH-1)
    private static MockMultipartFile requestPart(String json) {
        return new MockMultipartFile("request", "", MediaType.APPLICATION_JSON_VALUE,
                json.getBytes(StandardCharsets.UTF_8));
    }

    private ResultActions signup(String json) throws Exception {
        return mockMvc.perform(multipart("/auth/signup").file(requestPart(json)));
    }

    // ===== 성공 =====

    @Test
    void signup_success_returnsMemberAndTokens() throws Exception {
        signup(validJson())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.member.memberId").isNumber())
                .andExpect(jsonPath("$.member.email").value(email))
                .andExpect(jsonPath("$.member.nickname").value(nickname))
                .andExpect(jsonPath("$.member.birthday").value("2001-03-14"))
                .andExpect(jsonPath("$.member.statusMessage").value("아야 보러 왔어요"))
                .andExpect(jsonPath("$.member.profileImageUrl").isEmpty())
                .andExpect(jsonPath("$.member.role").value("MEMBER"))
                .andExpect(jsonPath("$.member.planCode").value("FREE"))
                .andExpect(jsonPath("$.member.createdAt", endsWith("+09:00")))
                .andExpect(jsonPath("$.tokens.accessToken").isNotEmpty())
                .andExpect(jsonPath("$.tokens.refreshToken").isNotEmpty())
                .andExpect(jsonPath("$.tokens.tokenType").value("Bearer"))
                .andExpect(jsonPath("$.tokens.accessTokenExpiresIn").value(1800));
    }

    @Test
    void signup_success_savesHashedPassword_consents_andFreePlan() throws Exception {
        signup(validJson()).andExpect(status().isOk());

        Member member = memberRepository.findByEmailIgnoreCaseAndStatusNot(email, MemberStatus.WITHDRAWN)
                .orElseThrow();
        // 비밀번호는 해시로만 저장
        assertThat(member.getPasswordHash()).isNotEqualTo(PASSWORD);
        assertThat(passwordEncoder.matches(PASSWORD, member.getPasswordHash())).isTrue();
        // 약관 동의 이력 2건, 버전은 앱이 보낸 값 그대로
        List<String> consents = jdbcTemplate.queryForList(
                "SELECT terms_type || ':' || terms_version FROM member_consents WHERE member_id = ? ORDER BY terms_type",
                String.class, member.getId());
        assertThat(consents).containsExactly("PRIVACY_POLICY:2026-10-01", "TERMS_OF_SERVICE:2026-10-01");
        // Free 구독 1건 (만료 없음)
        Integer freePlans = jdbcTemplate.queryForObject(
                "SELECT count(*) FROM subscriptions WHERE member_id = ? AND plan_code = 'FREE' AND expires_at IS NULL",
                Integer.class, member.getId());
        assertThat(freePlans).isEqualTo(1);
    }

    @Test
    void signup_storesRefreshTokenInRedis() throws Exception {
        String body = signup(validJson()).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        String refreshToken = JsonPath.read(body, "$.tokens.refreshToken");

        RefreshTokenClaims claims = jwtProvider.parseRefreshToken(refreshToken);
        assertThat(redisTemplate.hasKey("refresh:" + claims.memberId() + ":" + claims.tokenId())).isTrue();
    }

    @Test
    void signup_tokens_passAuthentication() throws Exception {
        String body = signup(validJson()).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        String accessToken = JsonPath.read(body, "$.tokens.accessToken");

        // 토큰이 있으면 인증을 통과해 404(없는 주소), 없으면 401
        mockMvc.perform(get("/no-such-path").header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken))
                .andExpect(status().isNotFound());
    }

    @Test
    void signup_withBlankStatusMessage_storesNull() throws Exception {
        signup(requestJson(email, PASSWORD, nickname, "2001-03-14", "   ", agreements(true, true)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.member.statusMessage").isEmpty());
    }

    @Test
    void signup_withImages_storesThem_andReturnsUrls() throws Exception {
        MockMultipartFile profileImage = new MockMultipartFile("profileImage", "profile.png",
                MediaType.IMAGE_PNG_VALUE, PNG);
        MockMultipartFile backgroundImage = new MockMultipartFile("backgroundImage", "bg.jpg",
                MediaType.IMAGE_JPEG_VALUE, JPEG);

        mockMvc.perform(multipart("/auth/signup").file(requestPart(validJson()))
                        .file(profileImage).file(backgroundImage))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.member.profileImageUrl",
                        matchesPattern("http://localhost:8080/api/images/members/\\d+/profile-[0-9a-f]{8}\\.png")))
                .andExpect(jsonPath("$.member.backgroundImageUrl",
                        matchesPattern("http://localhost:8080/api/images/members/\\d+/background-[0-9a-f]{8}\\.jpg")));

        Member member = memberRepository.findByEmailIgnoreCaseAndStatusNot(email, MemberStatus.WITHDRAWN)
                .orElseThrow();
        assertThat(imageStorage.contains(member.getProfileImageKey())).isTrue();
        assertThat(imageStorage.contains(member.getBackgroundImageKey())).isTrue();
    }

    @Test
    void signup_withoutImages_hasNoImageUrls() throws Exception {
        signup(validJson())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.member.profileImageUrl").isEmpty())
                .andExpect(jsonPath("$.member.backgroundImageUrl").isEmpty());
    }

    @Test
    void signup_withNotAllowedImageType_returns_422_andCreatesNoMember() throws Exception {
        MockMultipartFile gif = new MockMultipartFile("profileImage", "profile.gif", "image/gif",
                new byte[]{'G', 'I', 'F', '8', '9', 'a', 1, 2, 3});

        mockMvc.perform(multipart("/auth/signup").file(requestPart(validJson())).file(gif))
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("INVALID_FILE_TYPE"))
                .andExpect(jsonPath("$.message").value("허용되지 않는 파일 형식입니다."));

        assertThat(memberRepository.findByEmailIgnoreCaseAndStatusNot(email, MemberStatus.WITHDRAWN)).isEmpty();
    }

    // ===== 중복 =====

    @Test
    void signup_withDuplicateEmail_ignoringCase_returns_409() throws Exception {
        signup(validJson()).andExpect(status().isOk());

        signup(requestJson(email.toUpperCase(), PASSWORD, "o" + suffix, "2001-03-14", null, agreements(true, true)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("EMAIL_ALREADY_EXISTS"))
                .andExpect(jsonPath("$.message").value("이미 가입된 이메일입니다."));
    }

    @Test
    void signup_withDuplicateNickname_returns_409() throws Exception {
        signup(validJson()).andExpect(status().isOk());

        signup(requestJson("other-" + email, PASSWORD, nickname, "2001-03-14", null, agreements(true, true)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("NICKNAME_ALREADY_EXISTS"))
                .andExpect(jsonPath("$.message").value("이미 사용 중인 닉네임입니다."));
    }

    @Test
    void signup_withEmailAndNicknameOfWithdrawnMember_isAllowed() throws Exception {
        // 탈퇴한 회원의 이메일·닉네임은 다시 쓸 수 있다 (DB 부분 UNIQUE 인덱스와 같은 기준)
        memberRepository.saveAndFlush(new Member(email, "hashed", nickname, LocalDate.of(2000, 1, 1), null));
        jdbcTemplate.update("UPDATE members SET status = 'WITHDRAWN', withdrawn_at = now() WHERE email = ?", email);

        signup(validJson()).andExpect(status().isOk());
    }

    // ===== 입력값 검증 (400 VALIDATION_FAILED) =====

    @Test
    void signup_withPasswordWithoutDigit_returns_400() throws Exception {
        signup(requestJson(email, "peachpeach", nickname, "2001-03-14", null, agreements(true, true)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.message").value("비밀번호는 영문과 숫자를 포함해 8자 이상으로 입력해 주세요."));
    }

    @Test
    void signup_withShortPassword_returns_400() throws Exception {
        signup(requestJson(email, "peach12", nickname, "2001-03-14", null, agreements(true, true)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
    }

    @Test
    void signup_withRequiredTermNotAgreed_returns_400() throws Exception {
        signup(requestJson(email, PASSWORD, nickname, "2001-03-14", null, agreements(true, false)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.message").value("필수 약관에 모두 동의해 주세요."));
    }

    @Test
    void signup_withoutAgreements_returns_400() throws Exception {
        signup(requestJson(email, PASSWORD, nickname, "2001-03-14", null, "null"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.message").value("필수 약관에 모두 동의해 주세요."));
    }

    @Test
    void signup_withoutBirthday_returns_400() throws Exception {
        String json = validJson().replace("\"birthday\": \"2001-03-14\"", "\"birthday\": null");

        signup(json)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.message").value("생일을 입력해 주세요."));
    }

    @Test
    void signup_withInvalidBirthdayFormat_returns_400_withReason() throws Exception {
        // 없는 날짜(13월)와 다른 구분자 모두 형식 오류로 사유와 함께 거부
        for (String birthday : List.of("2001-13-01", "2001/03/14", "20010314")) {
            signup(requestJson(email, PASSWORD, nickname, birthday, null, agreements(true, true)))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                    .andExpect(jsonPath("$.message").value("날짜 형식이 올바르지 않습니다. YYYY-MM-DD 형식으로 입력해 주세요."));
        }
    }

    @Test
    void signup_withFutureBirthday_returns_400() throws Exception {
        String tomorrow = LocalDate.now().plusDays(1).toString();

        signup(requestJson(email, PASSWORD, nickname, tomorrow, null, agreements(true, true)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.message").value("생일은 오늘 이전 날짜로 입력해 주세요."));
    }

    @Test
    void signup_withBirthdayBefore1900_returns_400() throws Exception {
        signup(requestJson(email, PASSWORD, nickname, "1899-12-31", null, agreements(true, true)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.message").value("생일을 다시 확인해 주세요."));
    }

    @Test
    void signup_withTooShortNickname_returns_400() throws Exception {
        signup(requestJson(email, PASSWORD, "a", "2001-03-14", null, agreements(true, true)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.message").value("닉네임은 2~12자로 입력해 주세요."));
    }

    // ===== 요청 형식 오류 (400 INVALID_REQUEST) =====

    @Test
    void signup_withoutRequestPart_returns_400_invalidRequest() throws Exception {
        MockMultipartFile profileImage = new MockMultipartFile("profileImage", "profile.png",
                MediaType.IMAGE_PNG_VALUE, new byte[]{1, 2, 3});

        mockMvc.perform(multipart("/auth/signup").file(profileImage))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
    }

    @Test
    void signup_withJsonBodyInsteadOfMultipart_returns_400_invalidRequest() throws Exception {
        mockMvc.perform(post("/auth/signup").contentType(MediaType.APPLICATION_JSON).content(validJson()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
    }
}
