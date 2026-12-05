package com.peachfive.peachtalk.user;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.peachfive.peachtalk.common.mail.FakeEmailSender;
import com.peachfive.peachtalk.common.mail.FakeEmailSender.SentEmail;
import com.peachfive.peachtalk.user.entity.Member;
import com.peachfive.peachtalk.user.repository.MemberRepository;
import com.peachfive.peachtalk.user.service.PasswordResetCodeService;
import jakarta.persistence.EntityManager;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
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
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.annotation.Transactional;

// AUTH-8 비밀번호 재설정 코드 요청 (S15P31C109-112)을 실제 앱 설정·로컬 DB·Redis와 가짜 메일(FakeEmailSender)로 확인한다
// @Transactional: 테스트마다 끝나면 DB는 롤백된다. Redis 키는 @AfterEach에서 지운다
@SpringBootTest
@AutoConfigureMockMvc
@Transactional
class PasswordResetRequestTest {

    private static final Pattern CODE_IN_MAIL = Pattern.compile("인증 코드: (\\d{6})");

    @Autowired private MockMvc mockMvc;
    @Autowired private MemberRepository memberRepository;
    @Autowired private JdbcTemplate jdbcTemplate;
    @Autowired private EntityManager entityManager;
    @Autowired private StringRedisTemplate redisTemplate;
    @Autowired private FakeEmailSender fakeEmailSender;
    @Autowired private PasswordResetCodeService codeService;

    private final List<String> usedEmails = new ArrayList<>();
    private Member member;

    @BeforeEach
    void createMember() {
        member = memberRepository.saveAndFlush(new Member(newEmail("reset"), "hashed",
                "r" + UUID.randomUUID().toString().substring(0, 8), LocalDate.of(2001, 3, 14), null));
    }

    // 요청 제한·코드 키를 지운다 (다음 실행에서 429가 나지 않게)
    @AfterEach
    void deleteRedisKeys() {
        for (String email : usedEmails) {
            redisTemplate.delete(redisTemplate.keys("pwreset:*:" + emailKeyOf(email)));
        }
    }

    private String newEmail(String prefix) {
        String email = prefix + "-" + UUID.randomUUID().toString().substring(0, 8) + "@example.com";
        usedEmails.add(email);
        return email;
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

    private ResultActions requestCode(String email) throws Exception {
        return mockMvc.perform(post("/auth/password-reset/request")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"email\": \"" + email + "\"}"));
    }

    private void updateMember(String sql) {
        jdbcTemplate.update(sql, member.getId());
        entityManager.clear();
    }

    // 메일은 응답 뒤 다른 스레드에서 보내므로 잠깐 기다린다 (최대 3초)
    private SentEmail waitForMailTo(String to) throws InterruptedException {
        for (int i = 0; i < 60; i++) {
            Optional<SentEmail> sent = fakeEmailSender.lastSentTo(to);
            if (sent.isPresent()) {
                return sent.get();
            }
            Thread.sleep(50);
        }
        throw new AssertionError("메일이 오지 않음");
    }

    // 메일이 가지 않는 경우: 코드를 만들지 않으므로 대기 줄에도 들어가지 않는다. 혹시 늦게 갈 수 있어 잠깐 더 본다
    private void assertNoMailTo(String to) throws InterruptedException {
        Thread.sleep(200);
        assertThat(fakeEmailSender.countSentTo(to)).isZero();
    }

    private static String codeIn(SentEmail mail) {
        Matcher matcher = CODE_IN_MAIL.matcher(mail.text());
        assertThat(matcher.find()).as("메일 본문에 6자리 코드가 있어야 한다").isTrue();
        return matcher.group(1);
    }

    // ===== 가입된 회원 =====

    @Test
    void activeMember_returns204_andReceivesCodeMail() throws Exception {
        requestCode(member.getEmail())
                .andExpect(status().isNoContent())
                .andExpect(content().string(""));

        SentEmail mail = waitForMailTo(member.getEmail());
        assertThat(mail.subject()).isEqualTo("[피치톡] 비밀번호 재설정 인증 코드");
        assertThat(mail.text()).contains("10분");
        // 메일의 코드가 저장된 코드와 같다
        String code = codeIn(mail);
        assertThatCode(() -> codeService.verifyAndConsume(member.getEmail(), code)).doesNotThrowAnyException();
    }

    @Test
    void emailInDifferentCase_sendsToRegisteredAddress() throws Exception {
        requestCode(member.getEmail().toUpperCase())
                .andExpect(status().isNoContent());

        SentEmail mail = waitForMailTo(member.getEmail());
        assertThatCode(() -> codeService.verifyAndConsume(member.getEmail(), codeIn(mail)))
                .doesNotThrowAnyException();
    }

    // ===== 계정이 있는지 드러나지 않음 =====

    @Test
    void unknownEmail_returnsSame204_withoutMail() throws Exception {
        String unknown = newEmail("nobody");

        requestCode(unknown)
                .andExpect(status().isNoContent())
                .andExpect(content().string(""));

        assertNoMailTo(unknown);
        assertThat(redisTemplate.hasKey("pwreset:code:" + emailKeyOf(unknown))).isFalse();
    }

    @Test
    void withdrawnMember_returns204_withoutMail() throws Exception {
        updateMember("UPDATE members SET status = 'WITHDRAWN', withdrawn_at = now() WHERE id = ?");

        requestCode(member.getEmail())
                .andExpect(status().isNoContent());

        assertNoMailTo(member.getEmail());
    }

    @Test
    void suspendedMember_returns204_withoutMail() throws Exception {
        updateMember("UPDATE members SET status = 'SUSPENDED' WHERE id = ?");

        requestCode(member.getEmail())
                .andExpect(status().isNoContent());

        assertNoMailTo(member.getEmail());
    }

    // ===== 요청 제한 =====

    @Test
    void secondRequestWithin60Seconds_returns429() throws Exception {
        requestCode(member.getEmail()).andExpect(status().isNoContent());

        requestCode(member.getEmail())
                .andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.code").value("PASSWORD_RESET_TOO_MANY_REQUESTS"))
                .andExpect(jsonPath("$.message").value("잠시 후 다시 요청해 주세요."));
        waitForMailTo(member.getEmail());
        assertThat(fakeEmailSender.countSentTo(member.getEmail())).isEqualTo(1);
    }

    @Test
    void unknownEmail_isLimitedTheSameWay() throws Exception {
        // 가입되지 않은 이메일도 똑같이 막혀야 429 여부로 가입 여부를 알 수 없다
        String unknown = newEmail("nobody");
        requestCode(unknown).andExpect(status().isNoContent());

        requestCode(unknown)
                .andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.code").value("PASSWORD_RESET_TOO_MANY_REQUESTS"));
    }

    // ===== 입력 오류·공개 주소 =====

    @Test
    void invalidEmail_returns400() throws Exception {
        requestCode("not-an-email")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.message").value("이메일 형식이 올바르지 않습니다."));
    }

    @Test
    void blankEmail_returns400() throws Exception {
        mockMvc.perform(post("/auth/password-reset/request")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.message").value("이메일을 입력해 주세요."));
    }
}
