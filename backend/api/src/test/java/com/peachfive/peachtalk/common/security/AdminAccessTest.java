package com.peachfive.peachtalk.common.security;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.peachfive.peachtalk.common.security.AdminAccessTest.TestAdminController;
import com.peachfive.peachtalk.subscription.entity.Subscription;
import com.peachfive.peachtalk.subscription.repository.SubscriptionRepository;
import com.peachfive.peachtalk.user.entity.Member;
import com.peachfive.peachtalk.user.repository.MemberRepository;
import jakarta.persistence.EntityManager;
import java.time.LocalDate;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

// 관리자 API 권한 (S15P31C109-329)을 실제 앱 설정·로컬 DB로 확인한다
// - SecurityConfig: 토큰의 역할이 ADMIN이 아니면 403 ADMIN_REQUIRED
// - AdminAccessInterceptor: 요청마다 DB 기준으로 탈퇴·이용 제한·역할을 다시 확인
// 실제 관리자 API는 아직 없으므로 테스트 전용 컨트롤러(/admin/test)로 확인한다
// @Transactional: 테스트마다 끝나면 DB는 롤백된다
@SpringBootTest
@AutoConfigureMockMvc
@Transactional
@Import(TestAdminController.class)
class AdminAccessTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private MemberRepository memberRepository;
    @Autowired private SubscriptionRepository subscriptionRepository;
    @Autowired private JdbcTemplate jdbcTemplate;
    @Autowired private JwtProvider jwtProvider;
    @Autowired private EntityManager entityManager;

    // 테스트 전용 관리자 컨트롤러. 실제 서비스 코드에는 없다 (context-path 포함 /api/admin/test)
    @RestController
    static class TestAdminController {

        @GetMapping("/admin/test")
        String adminOnly() {
            return "ok";
        }
    }

    private Member admin;
    private Member member;

    // 기존 데이터와 겹치지 않는 관리자·일반 회원 + Free 구독. 관리자는 가입 후 DB에서 role을 바꾸는 방식 그대로 만든다
    @BeforeEach
    void createMembers() {
        admin = createMember("admin");
        jdbcTemplate.update("UPDATE members SET role = 'ADMIN' WHERE id = ?", admin.getId());
        member = createMember("member");
        entityManager.clear();
    }

    private Member createMember(String prefix) {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        Member created = memberRepository.saveAndFlush(new Member(prefix + "-" + suffix + "@example.com",
                "hashed", prefix.charAt(0) + suffix, LocalDate.of(2001, 3, 14), null));
        subscriptionRepository.saveAndFlush(Subscription.free(created.getId()));
        return created;
    }

    // 토큰은 로그인 없이 직접 만든다. 역할은 토큰을 만들 때의 값으로 고정된다
    private String token(Long memberId, String role) {
        return jwtProvider.createAccessToken(memberId, role);
    }

    // 회원 상태를 DB에서 직접 바꾼다. JPA가 기억해 둔 옛 상태를 비워야 새 상태를 읽는다
    private void update(String sql, Long memberId) {
        jdbcTemplate.update(sql, memberId);
        entityManager.clear();
    }

    private ResultActions getAdmin(String accessToken) throws Exception {
        return mockMvc.perform(get("/admin/test").header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken));
    }

    // ===== 성공 =====

    @Test
    void adminToken_returns_200() throws Exception {
        getAdmin(token(admin.getId(), "ADMIN"))
                .andExpect(status().isOk());
    }

    // ===== 인증 실패 (401) =====

    @Test
    void withoutToken_returns_401() throws Exception {
        mockMvc.perform(get("/admin/test"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("UNAUTHORIZED"));
    }

    @Test
    void withdrawnAdmin_returns_401() throws Exception {
        String token = token(admin.getId(), "ADMIN");
        update("UPDATE members SET status = 'WITHDRAWN', withdrawn_at = now() WHERE id = ?", admin.getId());

        getAdmin(token)
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("UNAUTHORIZED"));
    }

    // ===== 권한 없음 (403) =====

    @Test
    void memberToken_returns_403_adminRequired() throws Exception {
        getAdmin(token(member.getId(), "MEMBER"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("ADMIN_REQUIRED"))
                .andExpect(jsonPath("$.message").value("관리자만 이용할 수 있습니다."));
    }

    @Test
    void adminDemotedToMember_withOldAdminToken_returns_403_adminRequired() throws Exception {
        // 관리자일 때 받은 토큰은 만료 전까지 역할이 ADMIN으로 남지만, DB 기준으로 바로 막힌다
        String token = token(admin.getId(), "ADMIN");
        update("UPDATE members SET role = 'MEMBER' WHERE id = ?", admin.getId());

        getAdmin(token)
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("ADMIN_REQUIRED"));
    }

    @Test
    void memberPromotedToAdmin_withOldMemberToken_returns_403_adminRequired() throws Exception {
        // 반대로 새로 관리자가 되어도 회원 토큰으로는 들어갈 수 없다 (다시 로그인하면 관리자 토큰을 받는다)
        String token = token(member.getId(), "MEMBER");
        update("UPDATE members SET role = 'ADMIN' WHERE id = ?", member.getId());

        getAdmin(token)
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("ADMIN_REQUIRED"));
    }

    @Test
    void suspendedAdmin_returns_403_memberSuspended() throws Exception {
        String token = token(admin.getId(), "ADMIN");
        update("UPDATE members SET status = 'SUSPENDED' WHERE id = ?", admin.getId());

        getAdmin(token)
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("MEMBER_SUSPENDED"));
    }

    // ===== 기존 회원 API =====

    @Test
    void adminToken_canStillUseMemberApi() throws Exception {
        mockMvc.perform(get("/members/me")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token(admin.getId(), "ADMIN")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.role").value("ADMIN"));
    }
}
