package com.peachfive.peachtalk.user;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.BDDMockito.willAnswer;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.peachfive.peachtalk.subscription.service.SubscriptionService;
import com.peachfive.peachtalk.user.entity.MemberStatus;
import com.peachfive.peachtalk.user.repository.MemberRepository;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

// 가입 중간에 실패하면 반쯤 만들어진 계정이 남지 않는지 확인한다 (S15P31C109-91 완료 기준: 트랜잭션 테스트)
// @Transactional을 붙이지 않는다: 테스트 트랜잭션 안에서는 롤백 전 데이터가 보여서 실제 커밋 여부를 확인할 수 없다
// 대신 실패 시 남을 수 있는 데이터는 @AfterEach에서 지운다
@SpringBootTest
@AutoConfigureMockMvc
class AuthSignupRollbackTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private MemberRepository memberRepository;
    @Autowired private JdbcTemplate jdbcTemplate;

    // Free 구독 부여를 일부러 실패시키려고 가짜로 바꿔 끼운다
    @MockitoBean private SubscriptionService subscriptionService;

    private final String email = "rollback-" + UUID.randomUUID().toString().substring(0, 8) + "@example.com";

    @AfterEach
    void cleanUp() {
        jdbcTemplate.update("DELETE FROM member_consents WHERE member_id IN (SELECT id FROM members WHERE email = ?)", email);
        jdbcTemplate.update("DELETE FROM members WHERE email = ?", email);
    }

    @Test
    void signup_failingAtFreePlan_leavesNoMemberOrConsents() throws Exception {
        // Free 부여 직전까지는 회원이 실제로 저장되어 있었는지 기록한 뒤 실패시킨다
        AtomicBoolean memberSavedBeforeFailure = new AtomicBoolean(false);
        willAnswer(invocation -> {
            memberSavedBeforeFailure.set(
                    memberRepository.existsByEmailIgnoreCaseAndStatusNot(email, MemberStatus.WITHDRAWN));
            throw new IllegalStateException("Free 구독 부여 실패 (테스트용)");
        }).given(subscriptionService).grantFreePlan(anyLong());

        String json = """
                {
                  "email": "%s",
                  "password": "peach1234",
                  "nickname": "r%s",
                  "birthday": "2001-03-14",
                  "agreements": [
                    {"termsType": "TERMS_OF_SERVICE", "version": "2026-10-01", "agreed": true},
                    {"termsType": "PRIVACY_POLICY", "version": "2026-10-01", "agreed": true}
                  ]
                }
                """.formatted(email, UUID.randomUUID().toString().substring(0, 8));
        MockMultipartFile request = new MockMultipartFile("request", "", MediaType.APPLICATION_JSON_VALUE,
                json.getBytes(StandardCharsets.UTF_8));

        mockMvc.perform(multipart("/auth/signup").file(request))
                .andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.code").value("INTERNAL_ERROR"));

        // 실패 직전에는 저장되어 있었고
        assertThat(memberSavedBeforeFailure).isTrue();
        // 롤백 후에는 회원·약관 동의가 하나도 남지 않는다
        Integer members = jdbcTemplate.queryForObject(
                "SELECT count(*) FROM members WHERE email = ?", Integer.class, email);
        Integer consents = jdbcTemplate.queryForObject(
                "SELECT count(*) FROM member_consents mc JOIN members m ON m.id = mc.member_id WHERE m.email = ?",
                Integer.class, email);
        assertThat(members).isZero();
        assertThat(consents).isZero();
    }
}
