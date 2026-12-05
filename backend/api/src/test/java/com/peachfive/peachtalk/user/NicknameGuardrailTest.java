package com.peachfive.peachtalk.user;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.peachfive.peachtalk.common.security.JwtProvider;
import com.peachfive.peachtalk.subscription.entity.Subscription;
import com.peachfive.peachtalk.subscription.repository.SubscriptionRepository;
import com.peachfive.peachtalk.user.entity.Member;
import com.peachfive.peachtalk.user.entity.MemberStatus;
import com.peachfive.peachtalk.user.repository.MemberRepository;
import com.peachfive.peachtalk.user.service.FakeAiGuardrailClient;
import com.peachfive.peachtalk.user.service.RefreshTokenService;
import jakarta.persistence.EntityManager;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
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
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.annotation.Transactional;

// 회원가입(AUTH-1)·내 정보 수정(AUTH-6)의 닉네임 가드레일 검사 (S15P31C109-303)
// 기본 설정의 가짜 검사(FakeAiGuardrailClient)를 쓴다: 닉네임에 [차단]이 있으면 차단, 검사한 문장은 기록된다
// @MockitoBean을 쓰지 않는 이유: 새 Spring 컨텍스트(DB 연결 묶음)를 하나 더 만들어 전체 테스트에서 DB 연결이 모자란다
// 검사 서버 장애를 통과로 바꾸는 규칙은 연결부 테스트(FastApiGuardrailClientTest)에서 확인한다
// @Transactional: 테스트마다 끝나면 DB는 롤백된다. Redis의 Refresh Token은 @AfterEach에서 지운다
@SpringBootTest
@AutoConfigureMockMvc
@Transactional
class NicknameGuardrailTest {

    private static final String PASSWORD = "peach1234";

    @Autowired private MockMvc mockMvc;
    @Autowired private MemberRepository memberRepository;
    @Autowired private SubscriptionRepository subscriptionRepository;
    @Autowired private RefreshTokenService refreshTokenService;
    @Autowired private JwtProvider jwtProvider;
    @Autowired private EntityManager entityManager;
    @Autowired private FakeAiGuardrailClient guardrail;

    // 기존 데이터와 겹치지 않는 이메일·닉네임 (닉네임 2~12자)
    private final String suffix = UUID.randomUUID().toString().substring(0, 8);
    private final String email = "guard-" + suffix + "@example.com";
    private final String nickname = "g" + suffix;                                    // 9자, 통과
    private final String blockedNickname = suffix + FakeAiGuardrailClient.BLOCK_MARK; // 12자, 차단

    // @AfterEach는 테스트 트랜잭션이 롤백되기 전에 실행되므로, 이번 테스트에서 가입한 회원을 찾을 수 있다
    @AfterEach
    void cleanUpRefreshTokens() {
        memberRepository.findByEmailIgnoreCaseAndStatusNot(email, MemberStatus.WITHDRAWN)
                .ifPresent(member -> refreshTokenService.deleteAll(member.getId()));
    }

    // ===== 도우미 =====

    // request 파트는 Content-Type: application/json으로 보낸다 (Notion AUTH-1·AUTH-6)
    private static MockMultipartFile requestPart(String json) {
        return new MockMultipartFile("request", "", MediaType.APPLICATION_JSON_VALUE,
                json.getBytes(StandardCharsets.UTF_8));
    }

    private ResultActions signup(String nickname) throws Exception {
        String json = """
                {
                  "email": "%s",
                  "password": "%s",
                  "nickname": "%s",
                  "birthday": "2001-03-14",
                  "statusMessage": null,
                  "agreements": [
                    {"termsType": "TERMS_OF_SERVICE", "version": "2026-10-01", "agreed": true},
                    {"termsType": "PRIVACY_POLICY", "version": "2026-10-01", "agreed": true}
                  ]
                }
                """.formatted(email, PASSWORD, nickname);
        return mockMvc.perform(multipart("/auth/signup").file(requestPart(json)));
    }

    // 로그인 없이 바로 쓸 수 있는 테스트 회원 + Free 구독
    private Member createMember(String nickname) {
        Member created = memberRepository.saveAndFlush(new Member("guard-member-" + suffix + "@example.com",
                "hashed", nickname, LocalDate.of(2001, 3, 14), null));
        subscriptionRepository.saveAndFlush(Subscription.free(created.getId()));
        return created;
    }

    private ResultActions update(Member member, String json) throws Exception {
        String accessToken = jwtProvider.createAccessToken(member.getId(), member.getRole().name());
        return mockMvc.perform(multipart(HttpMethod.PATCH, "/members/me").file(requestPart(json))
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken));
    }

    // JPA가 기억해 둔 값이 아니라 DB 값을 보려고 비운 뒤 다시 읽는다
    private Member reload(Member member) {
        entityManager.clear();
        return memberRepository.findById(member.getId()).orElseThrow();
    }

    // ===== 회원가입 =====

    @Test
    void signup_blockedNickname_returns400_andSavesNothing() throws Exception {
        signup(blockedNickname)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("NICKNAME_NOT_ALLOWED"))
                .andExpect(jsonPath("$.message").value("사용할 수 없는 닉네임이에요."));

        // 회원이 저장되지 않았으므로 약관 동의·Free 구독도 생기지 않는다 (둘 다 회원 ID가 있어야 저장된다)
        assertThat(memberRepository.findByEmailIgnoreCaseAndStatusNot(email, MemberStatus.WITHDRAWN)).isEmpty();
    }

    // 검사 서버 장애·시간 초과도 연결부가 통과(false)로 돌려주므로 이 경우와 같다
    @Test
    void signup_passedNickname_signsUp() throws Exception {
        signup(nickname)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.member.nickname").value(nickname));

        assertThat(guardrail.wasChecked(nickname)).isTrue();
        assertThat(memberRepository.findByEmailIgnoreCaseAndStatusNot(email, MemberStatus.WITHDRAWN)).isPresent();
    }

    // 중복 닉네임은 409로 먼저 끝나고 검사 서버(GMS)를 부르지 않는다
    @Test
    void signup_duplicateNickname_returns409_withoutGuardrailCheck() throws Exception {
        createMember(nickname);

        signup(nickname)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("NICKNAME_ALREADY_EXISTS"));

        assertThat(guardrail.wasChecked(nickname)).isFalse();
    }

    // ===== 내 정보 수정 =====

    @Test
    void update_blockedNickname_returns400_andKeepsNickname() throws Exception {
        Member member = createMember(nickname);

        update(member, """
                {"nickname": "%s", "statusMessage": "코미 응원해요"}
                """.formatted(blockedNickname))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("NICKNAME_NOT_ALLOWED"));

        // 같은 요청의 상태 메시지도 저장되지 않는다
        Member reloaded = reload(member);
        assertThat(reloaded.getNickname()).isEqualTo(nickname);
        assertThat(reloaded.getStatusMessage()).isNull();
    }

    @Test
    void update_passedNickname_changesNickname() throws Exception {
        Member member = createMember(nickname);
        String newNickname = "n" + suffix;

        update(member, """
                {"nickname": "%s"}
                """.formatted(newNickname))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.nickname").value(newNickname));

        assertThat(guardrail.wasChecked(newNickname)).isTrue();
        assertThat(reload(member).getNickname()).isEqualTo(newNickname);
    }

    @Test
    void update_sameNickname_skipsGuardrailCheck() throws Exception {
        Member member = createMember(nickname);

        update(member, """
                {"nickname": "%s"}
                """.formatted(nickname))
                .andExpect(status().isOk());

        assertThat(guardrail.wasChecked(nickname)).isFalse();
    }

    // 닉네임 없이 상태 메시지만 바꾸면 검사하지 않는다 (상태 메시지는 이번 범위가 아니다)
    @Test
    void update_withoutNickname_skipsGuardrailCheck() throws Exception {
        Member member = createMember(nickname);

        update(member, """
                {"statusMessage": "코미 응원해요"}
                """)
                .andExpect(status().isOk());

        assertThat(guardrail.wasChecked("코미 응원해요")).isFalse();
        assertThat(guardrail.wasChecked(nickname)).isFalse();
    }
}
