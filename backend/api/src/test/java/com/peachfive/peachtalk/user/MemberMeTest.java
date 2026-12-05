package com.peachfive.peachtalk.user;

import static org.hamcrest.Matchers.endsWith;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.peachfive.peachtalk.common.security.JwtProperties;
import com.peachfive.peachtalk.common.security.JwtProvider;
import com.peachfive.peachtalk.subscription.entity.Subscription;
import com.peachfive.peachtalk.subscription.repository.SubscriptionRepository;
import com.peachfive.peachtalk.user.entity.Member;
import com.peachfive.peachtalk.user.repository.MemberRepository;
import jakarta.persistence.EntityManager;
import java.security.KeyPair;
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

// 내 정보 조회 API(AUTH-5)를 실제 앱 설정·로컬 DB로 호출해 확인한다
// Access Token은 로그인 없이 JwtProvider로 직접 만든다 → Redis에 저장되는 것이 없어 정리할 것도 없다
// @Transactional: 테스트마다 끝나면 DB는 롤백된다
@SpringBootTest
@AutoConfigureMockMvc
@Transactional
class MemberMeTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private MemberRepository memberRepository;
    @Autowired private SubscriptionRepository subscriptionRepository;
    @Autowired private JdbcTemplate jdbcTemplate;
    @Autowired private JwtProvider jwtProvider;
    @Autowired private JwtProperties jwtProperties;
    @Autowired private KeyPair jwtKeyPair;
    @Autowired private EntityManager entityManager;

    private Member member;

    // 기존 데이터와 겹치지 않는 테스트 회원 + Free 구독
    @BeforeEach
    void createMember() {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        member = memberRepository.saveAndFlush(new Member("me-" + suffix + "@example.com",
                "hashed", "m" + suffix, LocalDate.of(2001, 3, 14), "아야 보러 왔어요"));
        subscriptionRepository.saveAndFlush(Subscription.free(member.getId()));
    }

    private String accessToken(Member target) {
        return jwtProvider.createAccessToken(target.getId(), target.getRole().name());
    }

    // 회원 상태를 DB에서 직접 바꾼다. 테스트와 API가 같은 트랜잭션이라, JPA가 기억해 둔 옛 상태를 비워야 새 상태를 읽는다
    private void changeStatus(String sql) {
        jdbcTemplate.update(sql, member.getId());
        entityManager.clear();
    }

    private ResultActions getMe(String accessToken) throws Exception {
        return mockMvc.perform(get("/members/me").header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken));
    }

    // ===== 성공 =====

    @Test
    void getMe_returnsMyInfo() throws Exception {
        getMe(accessToken(member))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.memberId").value(member.getId()))
                .andExpect(jsonPath("$.email").value(member.getEmail()))
                .andExpect(jsonPath("$.nickname").value(member.getNickname()))
                .andExpect(jsonPath("$.birthday").value("2001-03-14"))
                .andExpect(jsonPath("$.profileImageUrl").isEmpty())
                .andExpect(jsonPath("$.backgroundImageUrl").isEmpty())
                .andExpect(jsonPath("$.statusMessage").value("아야 보러 왔어요"))
                .andExpect(jsonPath("$.role").value("MEMBER"))
                .andExpect(jsonPath("$.planCode").value("FREE"))
                .andExpect(jsonPath("$.createdAt", endsWith("+09:00")));
    }

    // ===== 인증 실패 (401) =====

    @Test
    void getMe_withoutToken_returns_401() throws Exception {
        mockMvc.perform(get("/members/me"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("UNAUTHORIZED"));
    }

    @Test
    void getMe_withExpiredToken_returns_401_accessTokenExpired() throws Exception {
        JwtProvider expiredIssuer = new JwtProvider(new JwtProperties(jwtProperties.issuer(), -60,
                jwtProperties.refreshTokenExpiresIn(), null, null), jwtKeyPair);

        getMe(expiredIssuer.createAccessToken(member.getId(), "MEMBER"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("ACCESS_TOKEN_EXPIRED"));
    }

    @Test
    void getMe_afterWithdrawal_returns_401() throws Exception {
        // 탈퇴 전에 받은 Access Token은 만료 전이라도 쓸 수 없다
        String token = accessToken(member);
        changeStatus("UPDATE members SET status = 'WITHDRAWN', withdrawn_at = now() WHERE id = ?");

        getMe(token)
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("UNAUTHORIZED"));
    }

    // ===== 이용 제한 (403) =====

    @Test
    void getMe_whenSuspended_returns_403() throws Exception {
        String token = accessToken(member);
        changeStatus("UPDATE members SET status = 'SUSPENDED' WHERE id = ?");

        getMe(token)
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("MEMBER_SUSPENDED"))
                .andExpect(jsonPath("$.message").value("이용 제한된 계정입니다."));
    }
}
