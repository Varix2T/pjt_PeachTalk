package com.peachfive.peachtalk.user;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import com.peachfive.peachtalk.common.mail.FakeEmailSender;
import com.peachfive.peachtalk.subscription.entity.Subscription;
import com.peachfive.peachtalk.subscription.repository.SubscriptionRepository;
import com.peachfive.peachtalk.user.entity.Member;
import com.peachfive.peachtalk.user.repository.MemberRepository;
import com.peachfive.peachtalk.user.service.PasswordResetCodeService;
import com.peachfive.peachtalk.user.service.RefreshTokenService;
import jakarta.persistence.EntityManager;
import java.time.LocalDate;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.annotation.Transactional;

// AUTH-9 비밀번호 재설정 (S15P31C109-112)을 실제 앱 설정·로컬 DB·Redis로 확인한다
// 티켓 완료 기준: 유효한 코드로 바뀌고 새 비밀번호로 로그인됨 / 만료·이미 쓴 코드는 거부 / 기존 Refresh Token으로 재발급 불가
// @Transactional: 테스트마다 끝나면 DB는 롤백된다. Redis 키(코드·요청 제한·Refresh Token)는 @AfterEach에서 지운다
@SpringBootTest
@AutoConfigureMockMvc
@Transactional
class PasswordResetConfirmTest {

    private static final String OLD_PASSWORD = "peach1234";
    private static final String NEW_PASSWORD = "peach5678";

    @Autowired private MockMvc mockMvc;
    @Autowired private MemberRepository memberRepository;
    @Autowired private SubscriptionRepository subscriptionRepository;
    @Autowired private PasswordEncoder passwordEncoder;
    @Autowired private JdbcTemplate jdbcTemplate;
    @Autowired private EntityManager entityManager;
    @Autowired private StringRedisTemplate redisTemplate;
    @Autowired private PasswordResetCodeService codeService;
    @Autowired private RefreshTokenService refreshTokenService;
    @Autowired private FakeEmailSender fakeEmailSender;

    private Member member;

    // 로그인할 수 있는 회원 (실제 비밀번호 해시 + Free 구독)
    @BeforeEach
    void createMember() {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        member = memberRepository.saveAndFlush(new Member("confirm-" + suffix + "@example.com",
                passwordEncoder.encode(OLD_PASSWORD), "c" + suffix, LocalDate.of(2001, 3, 14), null));
        subscriptionRepository.saveAndFlush(Subscription.free(member.getId()));
    }

    @AfterEach
    void deleteRedisKeys() {
        redisTemplate.delete(redisTemplate.keys("pwreset:*:" + emailKeyOf(member.getEmail())));
        refreshTokenService.deleteAll(member.getId());
    }

    private static String emailKeyOf(String email) {
        try {
            var method = PasswordResetCodeService.class.getDeclaredMethod("emailKey", String.class);
            method.setAccessible(true);
            return (String) method.invoke(null, email);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    private ResultActions confirm(String email, String code, String newPassword) throws Exception {
        return mockMvc.perform(post("/auth/password-reset/confirm")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"email\": \"%s\", \"code\": \"%s\", \"newPassword\": \"%s\"}"
                        .formatted(email, code, newPassword)));
    }

    private ResultActions login(String password) throws Exception {
        return mockMvc.perform(post("/auth/login")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"email\": \"%s\", \"password\": \"%s\"}".formatted(member.getEmail(), password)));
    }

    // 로그인해서 받은 Refresh Token (기기 하나)
    private String loginAndGetRefreshToken() throws Exception {
        String body = login(OLD_PASSWORD).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        return JsonPath.read(body, "$.tokens.refreshToken");
    }

    private ResultActions reissue(String refreshToken) throws Exception {
        return mockMvc.perform(post("/auth/reissue")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"refreshToken\": \"%s\"}".formatted(refreshToken)));
    }

    private void assertInvalidCode(ResultActions result) throws Exception {
        result.andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_RESET_CODE"))
                .andExpect(jsonPath("$.message").value("인증 코드가 올바르지 않거나 만료되었어요. 코드를 다시 요청해 주세요."));
    }

    private static String wrongCodeOf(String code) {
        return code.equals("000000") ? "000001" : "000000";
    }

    // ===== 성공 =====

    @Test
    void validCode_changesPassword_andNewPasswordLogsIn() throws Exception {
        String code = codeService.issue(member.getEmail());

        confirm(member.getEmail(), code, NEW_PASSWORD)
                .andExpect(status().isNoContent())
                .andExpect(content().string(""));

        login(NEW_PASSWORD).andExpect(status().isOk());
        login(OLD_PASSWORD)
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("INVALID_CREDENTIALS"));
    }

    @Test
    void afterReset_oldRefreshTokensOfAllDevices_cannotReissue() throws Exception {
        String phoneToken = loginAndGetRefreshToken();
        String tabletToken = loginAndGetRefreshToken();
        String code = codeService.issue(member.getEmail());

        confirm(member.getEmail(), code, NEW_PASSWORD).andExpect(status().isNoContent());

        reissue(phoneToken)
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("INVALID_REFRESH_TOKEN"));
        reissue(tabletToken)
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("INVALID_REFRESH_TOKEN"));
    }

    @Test
    void fullFlow_requestMail_thenConfirmWithCodeFromMail() throws Exception {
        mockMvc.perform(post("/auth/password-reset/request")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\": \"%s\"}".formatted(member.getEmail())))
                .andExpect(status().isNoContent());
        String code = codeFromMail(member.getEmail());

        confirm(member.getEmail(), code, NEW_PASSWORD).andExpect(status().isNoContent());

        login(NEW_PASSWORD).andExpect(status().isOk());
    }

    @Test
    void emailInDifferentCase_works() throws Exception {
        String code = codeService.issue(member.getEmail());

        confirm(member.getEmail().toUpperCase(), code, NEW_PASSWORD).andExpect(status().isNoContent());

        login(NEW_PASSWORD).andExpect(status().isOk());
    }

    // 메일은 응답 뒤 다른 스레드에서 보내므로 잠깐 기다린다 (최대 3초)
    private String codeFromMail(String to) throws InterruptedException {
        for (int i = 0; i < 60; i++) {
            Optional<FakeEmailSender.SentEmail> sent = fakeEmailSender.lastSentTo(to);
            if (sent.isPresent()) {
                Matcher matcher = Pattern.compile("인증 코드: (\\d{6})").matcher(sent.get().text());
                assertThat(matcher.find()).isTrue();
                return matcher.group(1);
            }
            Thread.sleep(50);
        }
        throw new AssertionError("메일이 오지 않음");
    }

    // ===== 코드 거부 (400 INVALID_RESET_CODE) =====

    @Test
    void usedCode_isRejected() throws Exception {
        String code = codeService.issue(member.getEmail());
        confirm(member.getEmail(), code, NEW_PASSWORD).andExpect(status().isNoContent());

        assertInvalidCode(confirm(member.getEmail(), code, "another123"));
        login(NEW_PASSWORD).andExpect(status().isOk());
    }

    @Test
    void expiredCode_isRejected() throws Exception {
        String code = codeService.issue(member.getEmail());
        // 10분이 지나 Redis가 지운 것처럼
        redisTemplate.delete("pwreset:code:" + emailKeyOf(member.getEmail()));

        assertInvalidCode(confirm(member.getEmail(), code, NEW_PASSWORD));
        login(OLD_PASSWORD).andExpect(status().isOk());
    }

    @Test
    void wrongCode_isRejected_andPasswordUnchanged() throws Exception {
        String code = codeService.issue(member.getEmail());

        assertInvalidCode(confirm(member.getEmail(), wrongCodeOf(code), NEW_PASSWORD));

        login(OLD_PASSWORD).andExpect(status().isOk());
    }

    @Test
    void afterFiveWrongCodes_correctCodeIsRejected() throws Exception {
        String code = codeService.issue(member.getEmail());
        for (int i = 0; i < 5; i++) {
            assertInvalidCode(confirm(member.getEmail(), wrongCodeOf(code), NEW_PASSWORD));
        }

        assertInvalidCode(confirm(member.getEmail(), code, NEW_PASSWORD));
        login(OLD_PASSWORD).andExpect(status().isOk());
    }

    @Test
    void withoutRequestedCode_isRejected() throws Exception {
        assertInvalidCode(confirm(member.getEmail(), "123456", NEW_PASSWORD));
    }

    @Test
    void unknownEmail_isRejectedTheSameWay() throws Exception {
        assertInvalidCode(confirm("nobody-" + member.getEmail(), "123456", NEW_PASSWORD));
    }

    @Test
    void memberSuspendedAfterCode_isRejectedTheSameWay() throws Exception {
        String code = codeService.issue(member.getEmail());
        jdbcTemplate.update("UPDATE members SET status = 'SUSPENDED' WHERE id = ?", member.getId());
        entityManager.clear();

        assertInvalidCode(confirm(member.getEmail(), code, NEW_PASSWORD));
    }

    // ===== 입력 오류 (400 VALIDATION_FAILED). 코드는 소모되지 않는다 =====

    @Test
    void weakPassword_returns400_andCodeStillUsable() throws Exception {
        String code = codeService.issue(member.getEmail());

        confirm(member.getEmail(), code, "onlyletters")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.message").value("비밀번호는 영문과 숫자를 포함해 8자 이상으로 입력해 주세요."));

        confirm(member.getEmail(), code, NEW_PASSWORD).andExpect(status().isNoContent());
    }

    @Test
    void codeNotSixDigits_returns400() throws Exception {
        confirm(member.getEmail(), "12ab", NEW_PASSWORD)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.message").value("인증 코드는 숫자 6자리로 입력해 주세요."));
    }
}
