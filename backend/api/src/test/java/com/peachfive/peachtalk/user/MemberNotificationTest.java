package com.peachfive.peachtalk.user;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.peachfive.peachtalk.common.security.JwtProvider;
import com.peachfive.peachtalk.subscription.entity.Subscription;
import com.peachfive.peachtalk.subscription.repository.SubscriptionRepository;
import com.peachfive.peachtalk.user.entity.Member;
import com.peachfive.peachtalk.user.entity.PushPlatform;
import com.peachfive.peachtalk.user.entity.PushToken;
import com.peachfive.peachtalk.user.repository.MemberRepository;
import com.peachfive.peachtalk.user.repository.PushTokenRepository;
import jakarta.persistence.EntityManager;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.annotation.Transactional;

// 기기 토큰 등록·삭제와 알림 설정 API (S15P31C109-280)를 실제 앱 설정·로컬 DB로 호출해 확인한다
// Access Token은 JwtProvider로 직접 만든다 (Redis에 남는 것 없음). @Transactional: 테스트마다 끝나면 DB는 롤백된다
@SpringBootTest
@AutoConfigureMockMvc
@Transactional
class MemberNotificationTest {

    private static final String PUSH_TOKENS = "/members/me/push-tokens";
    private static final String SETTINGS = "/members/me/notification-settings";

    @Autowired private MockMvc mockMvc;
    @Autowired private MemberRepository memberRepository;
    @Autowired private SubscriptionRepository subscriptionRepository;
    @Autowired private PushTokenRepository pushTokenRepository;
    @Autowired private JwtProvider jwtProvider;
    @Autowired private JdbcTemplate jdbcTemplate;
    @Autowired private EntityManager entityManager;

    private Member member;
    private Member other;
    private String token;   // 이 테스트에서만 쓰는 FCM 토큰 흉내 (실제 토큰은 160자 안팎, 글자는 영숫자·:·-·_)

    @BeforeEach
    void createMembers() {
        member = newMember("noti");
        other = newMember("noti2");
        token = "fcm-token:" + UUID.randomUUID() + "_" + UUID.randomUUID();
    }

    private Member newMember(String prefix) {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        Member created = memberRepository.saveAndFlush(new Member(prefix + "-" + suffix + "@example.com",
                "hashed", prefix.substring(0, 2) + suffix, LocalDate.of(2001, 3, 14), null));
        subscriptionRepository.saveAndFlush(Subscription.free(created.getId()));
        return created;
    }

    private String accessToken(Member target) {
        return jwtProvider.createAccessToken(target.getId(), target.getRole().name());
    }

    private ResultActions register(Member who, String body) throws Exception {
        return mockMvc.perform(post(PUSH_TOKENS)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken(who))
                .contentType(MediaType.APPLICATION_JSON)
                .content(body));
    }

    private ResultActions patchSettings(Member who, String body) throws Exception {
        return mockMvc.perform(patch(SETTINGS)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken(who))
                .contentType(MediaType.APPLICATION_JSON)
                .content(body));
    }

    private String registerBody(String platform) {
        return "{\"token\":\"" + token + "\",\"platform\":\"" + platform + "\"}";
    }

    // 테스트와 API가 같은 트랜잭션이라, JPA가 기억해 둔 상태를 비우고 DB에서 다시 읽는다
    private List<PushToken> tokensOf(Member who) {
        entityManager.flush();
        entityManager.clear();
        return pushTokenRepository.findAllByMemberId(who.getId());
    }

    // ===== 기기 토큰 등록 =====

    @Test
    void register_savesToken_forMe() throws Exception {
        register(member, registerBody("ANDROID")).andExpect(status().isNoContent());

        List<PushToken> tokens = tokensOf(member);
        assertThat(tokens).hasSize(1);
        assertThat(tokens.getFirst().getToken()).isEqualTo(token);
        assertThat(tokens.getFirst().getPlatform()).isEqualTo(PushPlatform.ANDROID);
    }

    @Test
    void register_sameTokenAgain_keepsOneRow() throws Exception {
        register(member, registerBody("ANDROID")).andExpect(status().isNoContent());
        register(member, registerBody("IOS")).andExpect(status().isNoContent());

        List<PushToken> tokens = tokensOf(member);
        assertThat(tokens).hasSize(1);
        assertThat(tokens.getFirst().getPlatform()).isEqualTo(PushPlatform.IOS);
    }

    @Test
    void register_sameTokenByOtherMember_movesTokenToThatMember() throws Exception {
        // 기기 공유: 같은 폰에서 다른 회원이 로그인하면 그 회원 것이 된다
        register(member, registerBody("ANDROID")).andExpect(status().isNoContent());
        register(other, registerBody("ANDROID")).andExpect(status().isNoContent());

        assertThat(tokensOf(member)).isEmpty();
        assertThat(tokensOf(other)).extracting(PushToken::getToken).containsExactly(token);
    }

    @Test
    void register_secondDevice_keepsBoth() throws Exception {
        register(member, registerBody("ANDROID")).andExpect(status().isNoContent());
        token = "fcm-token:" + UUID.randomUUID();
        register(member, registerBody("IOS")).andExpect(status().isNoContent());

        assertThat(tokensOf(member)).hasSize(2);
    }

    @Test
    void register_blankToken_returns_400() throws Exception {
        register(member, "{\"token\":\" \",\"platform\":\"ANDROID\"}")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.message").value("기기 토큰을 입력해 주세요."));
    }

    @Test
    void register_unknownPlatform_returns_400() throws Exception {
        register(member, registerBody("WEB"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
    }

    @Test
    void register_withoutToken_returns_401() throws Exception {
        mockMvc.perform(post(PUSH_TOKENS).contentType(MediaType.APPLICATION_JSON).content(registerBody("ANDROID")))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("UNAUTHORIZED"));
    }

    @Test
    void register_whenSuspended_returns_403() throws Exception {
        jdbcTemplate.update("UPDATE members SET status = 'SUSPENDED' WHERE id = ?", member.getId());
        entityManager.clear();

        register(member, registerBody("ANDROID"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("MEMBER_SUSPENDED"));
    }

    // ===== 기기 토큰 삭제 =====

    @Test
    void delete_removesMyToken() throws Exception {
        register(member, registerBody("ANDROID")).andExpect(status().isNoContent());

        mockMvc.perform(delete(PUSH_TOKENS + "/" + token)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken(member)))
                .andExpect(status().isNoContent());

        assertThat(tokensOf(member)).isEmpty();
    }

    @Test
    void delete_unknownToken_returns_204() throws Exception {
        mockMvc.perform(delete(PUSH_TOKENS + "/no-such-token")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken(member)))
                .andExpect(status().isNoContent());
    }

    @Test
    void delete_otherMembersToken_returns_204_andKeepsIt() throws Exception {
        register(other, registerBody("ANDROID")).andExpect(status().isNoContent());

        mockMvc.perform(delete(PUSH_TOKENS + "/" + token)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken(member)))
                .andExpect(status().isNoContent());

        assertThat(tokensOf(other)).hasSize(1);
    }

    // ===== 알림 설정 =====

    @Test
    void getSettings_defaultsToBothEnabled() throws Exception {
        mockMvc.perform(get(SETTINGS).header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken(member)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.pushEnabled").value(true))
                .andExpect(jsonPath("$.proactiveEnabled").value(true));
    }

    @Test
    void patchSettings_changesOnlySentField() throws Exception {
        patchSettings(member, "{\"pushEnabled\":false}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.pushEnabled").value(false))
                .andExpect(jsonPath("$.proactiveEnabled").value(true));

        entityManager.flush();
        entityManager.clear();
        Member reloaded = memberRepository.findById(member.getId()).orElseThrow();
        assertThat(reloaded.isPushEnabled()).isFalse();
        assertThat(reloaded.isProactiveEnabled()).isTrue();

        // DB 컬럼에도 반영된다 (배치 스캔·발송 잡은 SQL로 이 값을 읽는다)
        Boolean pushEnabled = jdbcTemplate.queryForObject(
                "SELECT push_enabled FROM members WHERE id = ?", Boolean.class, member.getId());
        assertThat(pushEnabled).isFalse();
    }

    @Test
    void patchSettings_proactiveOff() throws Exception {
        patchSettings(member, "{\"proactiveEnabled\":false}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.pushEnabled").value(true))
                .andExpect(jsonPath("$.proactiveEnabled").value(false));
    }

    @Test
    void patchSettings_empty_returns_400() throws Exception {
        patchSettings(member, "{}")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.message").value("바꿀 알림 설정을 하나 이상 보내 주세요."));
    }

    @Test
    void getSettings_withoutToken_returns_401() throws Exception {
        mockMvc.perform(get(SETTINGS))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("UNAUTHORIZED"));
    }
}
