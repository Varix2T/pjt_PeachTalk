package com.peachfive.peachtalk.user;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.peachfive.peachtalk.common.security.JwtProvider;
import com.peachfive.peachtalk.subscription.entity.Subscription;
import com.peachfive.peachtalk.subscription.repository.SubscriptionRepository;
import com.peachfive.peachtalk.user.entity.Member;
import com.peachfive.peachtalk.user.repository.MemberRepository;
import jakarta.persistence.EntityManager;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.UUID;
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
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockMultipartHttpServletRequestBuilder;
import org.springframework.transaction.annotation.Transactional;

// 내 정보 수정 API(AUTH-6, 이미지 제외)를 실제 앱 설정·로컬 DB로 호출해 확인한다
// Access Token은 로그인 없이 JwtProvider로 직접 만든다 → Redis에 저장되는 것이 없어 정리할 것도 없다
// @Transactional: 테스트마다 끝나면 DB는 롤백된다
@SpringBootTest
@AutoConfigureMockMvc
@Transactional
class MemberUpdateTest {

    private static final String STATUS_MESSAGE = "아야 보러 왔어요";

    @Autowired private MockMvc mockMvc;
    @Autowired private MemberRepository memberRepository;
    @Autowired private SubscriptionRepository subscriptionRepository;
    @Autowired private JdbcTemplate jdbcTemplate;
    @Autowired private JwtProvider jwtProvider;
    @Autowired private EntityManager entityManager;

    private Member member;
    private String accessToken;

    @BeforeEach
    void createMember() {
        member = createMember("update-");
        accessToken = jwtProvider.createAccessToken(member.getId(), member.getRole().name());
    }

    // ===== 도우미 =====

    // 기존 데이터와 겹치지 않는 테스트 회원 + Free 구독
    private Member createMember(String emailPrefix) {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        Member created = memberRepository.saveAndFlush(new Member(emailPrefix + suffix + "@example.com",
                "hashed", "u" + suffix, LocalDate.of(2001, 3, 14), STATUS_MESSAGE));
        subscriptionRepository.saveAndFlush(Subscription.free(created.getId()));
        return created;
    }

    // request 파트는 Content-Type: application/json으로 보낸다 (Notion AUTH-6)
    private static MockMultipartFile requestPart(String json) {
        return new MockMultipartFile("request", "", MediaType.APPLICATION_JSON_VALUE,
                json.getBytes(StandardCharsets.UTF_8));
    }

    private static MockMultipartHttpServletRequestBuilder patchMe() {
        return multipart(HttpMethod.PATCH, "/members/me");
    }

    private ResultActions update(String json) throws Exception {
        return mockMvc.perform(patchMe().file(requestPart(json))
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken));
    }

    // DB에 실제로 저장된 값을 읽는다. JPA가 기억해 둔 값이 아니라 DB 값을 보려고 비운 뒤 다시 읽는다
    private Member reload() {
        entityManager.clear();
        return memberRepository.findById(member.getId()).orElseThrow();
    }

    // ===== 보낸 값만 수정 =====

    @Test
    void update_nicknameOnly_changesNickname_andKeepsStatusMessage() throws Exception {
        String newNickname = "n" + UUID.randomUUID().toString().substring(0, 8);

        update("""
                {"nickname": "%s"}
                """.formatted(newNickname))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.nickname").value(newNickname))
                .andExpect(jsonPath("$.statusMessage").value(STATUS_MESSAGE));

        assertThat(reload().getNickname()).isEqualTo(newNickname);
        assertThat(reload().getStatusMessage()).isEqualTo(STATUS_MESSAGE);
    }

    @Test
    void update_statusMessageOnly_changesStatusMessage_andKeepsNickname() throws Exception {
        update("""
                {"statusMessage": "코미 응원해요"}
                """)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.nickname").value(member.getNickname()))
                .andExpect(jsonPath("$.statusMessage").value("코미 응원해요"));

        assertThat(reload().getStatusMessage()).isEqualTo("코미 응원해요");
    }

    @Test
    void update_withEmptyStatusMessage_deletesIt() throws Exception {
        update("""
                {"statusMessage": ""}
                """)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.statusMessage").isEmpty());

        assertThat(reload().getStatusMessage()).isNull();
    }

    @Test
    void update_withNullValues_changesNothing() throws Exception {
        update("""
                {"nickname": null, "statusMessage": null}
                """)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.nickname").value(member.getNickname()))
                .andExpect(jsonPath("$.statusMessage").value(STATUS_MESSAGE));
    }

    @Test
    void update_withEmptyJson_returnsCurrentInfo() throws Exception {
        update("{}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.memberId").value(member.getId()))
                .andExpect(jsonPath("$.nickname").value(member.getNickname()))
                .andExpect(jsonPath("$.statusMessage").value(STATUS_MESSAGE));
    }

    @Test
    void update_withoutRequestPart_returnsCurrentInfo() throws Exception {
        // 이미지만 바꾸는 경우처럼 request 파트 없이 보내도 된다 (Notion AUTH-6: request 선택)
        mockMvc.perform(patchMe().header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.nickname").value(member.getNickname()))
                .andExpect(jsonPath("$.statusMessage").value(STATUS_MESSAGE));
    }

    @Test
    void update_isReflectedInGetMe() throws Exception {
        update("""
                {"statusMessage": "니아 최고"}
                """).andExpect(status().isOk());

        mockMvc.perform(get("/members/me").header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.statusMessage").value("니아 최고"));
    }

    // ===== 생일은 수정 불가 =====

    @Test
    void update_withBirthday_ignoresIt() throws Exception {
        // 생일은 가입 때만 입력한다. 보내도 오류 없이 무시하고 다른 값은 반영한다
        update("""
                {"birthday": "1999-12-31", "statusMessage": "생일은 그대로"}
                """)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.birthday").value("2001-03-14"))
                .andExpect(jsonPath("$.statusMessage").value("생일은 그대로"));

        assertThat(reload().getBirthday()).isEqualTo(LocalDate.of(2001, 3, 14));
    }

    // ===== 닉네임 중복 =====

    @Test
    void update_withOtherMembersNickname_returns_409() throws Exception {
        Member other = createMember("update-other-");

        update("""
                {"nickname": "%s"}
                """.formatted(other.getNickname()))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("NICKNAME_ALREADY_EXISTS"))
                .andExpect(jsonPath("$.message").value("이미 사용 중인 닉네임입니다."));

        assertThat(reload().getNickname()).isEqualTo(member.getNickname());
    }

    @Test
    void update_withMyCurrentNickname_isAllowed() throws Exception {
        update("""
                {"nickname": "%s", "statusMessage": "닉네임은 그대로"}
                """.formatted(member.getNickname()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.nickname").value(member.getNickname()))
                .andExpect(jsonPath("$.statusMessage").value("닉네임은 그대로"));
    }

    @Test
    void update_withWithdrawnMembersNickname_isAllowed() throws Exception {
        // 탈퇴한 회원의 닉네임은 다시 쓸 수 있다 (DB 부분 UNIQUE 인덱스와 같은 기준)
        Member withdrawn = createMember("update-withdrawn-");
        jdbcTemplate.update("UPDATE members SET status = 'WITHDRAWN', withdrawn_at = now() WHERE id = ?",
                withdrawn.getId());
        entityManager.clear();

        update("""
                {"nickname": "%s"}
                """.formatted(withdrawn.getNickname()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.nickname").value(withdrawn.getNickname()));
    }

    // ===== 입력값 검증 (400 VALIDATION_FAILED) =====

    @Test
    void update_withTooShortNickname_returns_400() throws Exception {
        update("""
                {"nickname": "a"}
                """)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.message").value("닉네임은 2~12자로 입력해 주세요."));
    }

    @Test
    void update_withTooLongNickname_returns_400() throws Exception {
        update("""
                {"nickname": "abcdefghijklm"}
                """)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
    }

    @Test
    void update_withBlankNickname_returns_400() throws Exception {
        // 공백만 있는 닉네임은 길이 검사를 통과하지만 거부한다
        update("""
                {"nickname": "   "}
                """)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.message").value("닉네임은 2~12자로 입력해 주세요."));

        assertThat(reload().getNickname()).isEqualTo(member.getNickname());
    }

    @Test
    void update_withTooLongStatusMessage_returns_400() throws Exception {
        update("""
                {"statusMessage": "%s"}
                """.formatted("가".repeat(61)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.message").value("상태 메시지는 60자 이하로 입력해 주세요."));
    }

    // ===== 인증·회원 상태 =====

    @Test
    void update_withoutToken_returns_401() throws Exception {
        mockMvc.perform(patchMe().file(requestPart("{\"statusMessage\": \"x\"}")))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("UNAUTHORIZED"));
    }

    @Test
    void update_whenSuspended_returns_403_andChangesNothing() throws Exception {
        jdbcTemplate.update("UPDATE members SET status = 'SUSPENDED' WHERE id = ?", member.getId());
        entityManager.clear();

        update("""
                {"statusMessage": "바꾸면 안 됨"}
                """)
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("MEMBER_SUSPENDED"));

        assertThat(reload().getStatusMessage()).isEqualTo(STATUS_MESSAGE);
    }

    @Test
    void update_afterWithdrawal_returns_401() throws Exception {
        jdbcTemplate.update("UPDATE members SET status = 'WITHDRAWN', withdrawn_at = now() WHERE id = ?",
                member.getId());
        entityManager.clear();

        update("""
                {"statusMessage": "바꾸면 안 됨"}
                """)
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("UNAUTHORIZED"));
    }

    // ===== 요청 형식 오류 (400 INVALID_REQUEST) =====

    @Test
    void update_withJsonBodyInsteadOfMultipart_returns_400_invalidRequest() throws Exception {
        mockMvc.perform(patch("/members/me")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"statusMessage\": \"x\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
    }
}
