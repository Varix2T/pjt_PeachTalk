package com.peachfive.peachtalk.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsInAnyOrder;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.not;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.peachfive.peachtalk.admin.dto.AdminEmailMask;
import com.peachfive.peachtalk.common.security.JwtProvider;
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
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.annotation.Transactional;

// 관리자 회원 API (S15P31C109-340)를 실제 앱 설정·로컬 DB로 확인한다
// GET /api/admin/members, GET /api/admin/members/{id}, PATCH /api/admin/members/{id}/status
// 로컬 DB에는 다른 회원이 많으므로, 이 테스트가 만든 회원만 걸리도록 매번 새 꼬리표(tag)로 검색한다
// @Transactional: 테스트마다 끝나면 DB는 롤백된다
@SpringBootTest
@AutoConfigureMockMvc
@Transactional
class AdminMemberApiTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private MemberRepository memberRepository;
    @Autowired private SubscriptionRepository subscriptionRepository;
    @Autowired private JdbcTemplate jdbcTemplate;
    @Autowired private JwtProvider jwtProvider;
    @Autowired private EntityManager entityManager;

    private String tag;          // 이번 테스트 회원의 이메일에만 들어가는 8글자
    private Member admin;
    private Member alice;        // 정상 회원
    private Member bob;          // 정상 회원
    private Member gone;         // 탈퇴 회원
    private String adminToken;

    @BeforeEach
    void setUp() {
        tag = UUID.randomUUID().toString().substring(0, 8);
        admin = createMember("admin-" + tag + "@example.com", "관" + tag);
        jdbcTemplate.update("UPDATE members SET role = 'ADMIN' WHERE id = ?", admin.getId());
        alice = createMember("alice-" + tag + "@example.com", "앨" + tag);
        bob = createMember("bob-" + tag + "@example.com", "밥" + tag);
        gone = createMember("gone-" + tag + "@example.com", "탈" + tag);
        jdbcTemplate.update("""
                UPDATE members SET status = 'WITHDRAWN', withdrawn_at = now(), withdrawal_reason = '테스트 탈퇴'
                WHERE id = ?
                """, gone.getId());
        entityManager.clear();
        adminToken = jwtProvider.createAccessToken(admin.getId(), "ADMIN");
    }

    private Member createMember(String email, String nickname) {
        Member created = memberRepository.saveAndFlush(
                new Member(email, "hashed-password", nickname, LocalDate.of(2001, 3, 14), "상태 메시지"));
        subscriptionRepository.saveAndFlush(Subscription.free(created.getId()));
        return created;
    }

    private ResultActions getAs(String token, String path) throws Exception {
        return mockMvc.perform(get(path).header(HttpHeaders.AUTHORIZATION, "Bearer " + token));
    }

    // 검색 조건을 이름·값 쌍으로 받는다. param()으로 넣어야 %·한글이 값 그대로 전달된다
    private ResultActions list(String... nameValues) throws Exception {
        MockHttpServletRequestBuilder request = get("/admin/members")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken);
        for (int i = 0; i < nameValues.length; i += 2) {
            request.param(nameValues[i], nameValues[i + 1]);
        }
        return mockMvc.perform(request);
    }

    private ResultActions changeStatus(Long memberId, String body) throws Exception {
        return mockMvc.perform(patch("/admin/members/" + memberId + "/status")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content(body));
    }

    private String statusOf(Member member) {
        entityManager.flush();
        return jdbcTemplate.queryForObject("SELECT status FROM members WHERE id = ?", String.class, member.getId());
    }

    // ===== 목록 =====

    @Test
    void list_keywordMatchesEmail_caseInsensitive_newestFirst() throws Exception {
        list("keyword", tag.toUpperCase())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements").value(4))
                .andExpect(jsonPath("$.page").value(0))
                .andExpect(jsonPath("$.size").value(20))
                // 최근 가입 순 (id 내림차순)
                .andExpect(jsonPath("$.items[0].id").value(gone.getId()))
                .andExpect(jsonPath("$.items[3].id").value(admin.getId()))
                .andExpect(jsonPath("$.items[3].role").value("ADMIN"))
                .andExpect(jsonPath("$.items[0].status").value("WITHDRAWN"))
                .andExpect(jsonPath("$.items[2].email").value(AdminEmailMask.mask("alice-" + tag + "@example.com")))
                .andExpect(jsonPath("$.items[2].nickname").value("앨" + tag))
                // 비밀번호는 어떤 형태로도 내보내지 않는다
                .andExpect(jsonPath("$.items[0].passwordHash").doesNotExist())
                .andExpect(jsonPath("$.items[0].password").doesNotExist());
    }

    @Test
    void list_keywordMatchesNickname() throws Exception {
        list("keyword", "밥" + tag)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements").value(1))
                .andExpect(jsonPath("$.items[0].id").value(bob.getId()));
    }

    @Test
    void list_statusFilter() throws Exception {
        list("keyword", tag, "status", "WITHDRAWN")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements").value(1))
                .andExpect(jsonPath("$.items[0].id").value(gone.getId()));

        list("keyword", tag, "status", "ACTIVE")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[*].id", containsInAnyOrder(
                        admin.getId().intValue(), alice.getId().intValue(), bob.getId().intValue())));
    }

    @Test
    void list_pagination() throws Exception {
        list("keyword", tag, "size", "3", "page", "0")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements").value(4))
                .andExpect(jsonPath("$.items", hasSize(3)))
                .andExpect(jsonPath("$.items[0].id").value(gone.getId()));

        list("keyword", tag, "size", "3", "page", "1")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements").value(4))
                .andExpect(jsonPath("$.items", hasSize(1)))
                .andExpect(jsonPath("$.items[0].id").value(admin.getId()));
    }

    @Test
    void list_withoutKeyword_returnsMembers() throws Exception {
        // 조건이 없으면 전체 회원. 방금 만든 회원이 가장 최근이라 첫 페이지 맨 앞에 온다
        getAs(adminToken, "/admin/members")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].id").value(gone.getId()));
    }

    @Test
    void list_keywordWildcardsAreLiteral() throws Exception {
        // %나 _는 "아무 글자"가 아니라 글자 그대로 찾는다. 이메일에 %가 없으므로 아무도 안 걸린다
        list("keyword", "%" + tag)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements").value(0));
        list("keyword", "alice_" + tag)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements").value(0));
    }

    @Test
    void list_invalidPageOrSizeOrStatus_returns_400() throws Exception {
        list("page", "-1").andExpect(status().isBadRequest());
        list("size", "0").andExpect(status().isBadRequest());
        list("size", "101").andExpect(status().isBadRequest());
        list("status", "BANNED").andExpect(status().isBadRequest());
    }

    // ===== 상세 =====

    @Test
    void detail_returnsProfileAndPlan_withoutPassword() throws Exception {
        getAs(adminToken, "/admin/members/" + alice.getId())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(alice.getId()))
                .andExpect(jsonPath("$.email").value(AdminEmailMask.mask("alice-" + tag + "@example.com")))
                .andExpect(jsonPath("$.nickname").value("앨" + tag))
                .andExpect(jsonPath("$.birthday").value("2001-03-14"))
                .andExpect(jsonPath("$.statusMessage").value("상태 메시지"))
                .andExpect(jsonPath("$.role").value("MEMBER"))
                .andExpect(jsonPath("$.status").value("ACTIVE"))
                .andExpect(jsonPath("$.planCode").value("FREE"))
                .andExpect(jsonPath("$.pushEnabled").value(true))
                .andExpect(jsonPath("$.proactiveEnabled").value(true))
                .andExpect(jsonPath("$.createdAt").exists())
                .andExpect(jsonPath("$.withdrawnAt").isEmpty())
                .andExpect(jsonPath("$.passwordHash").doesNotExist())
                .andExpect(jsonPath("$.password").doesNotExist());
    }

    @Test
    void detail_withdrawnMember_showsWithdrawalInfo() throws Exception {
        getAs(adminToken, "/admin/members/" + gone.getId())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("WITHDRAWN"))
                .andExpect(jsonPath("$.withdrawnAt").exists())
                .andExpect(jsonPath("$.withdrawalReason").value("테스트 탈퇴"));
    }

    @Test
    void detail_unknownId_returns_404() throws Exception {
        getAs(adminToken, "/admin/members/999999999")
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("NOT_FOUND"));
    }

    // ===== 이용 제한·해제 =====

    @Test
    void suspend_blocksMemberOnAppApi_andRestore_unblocks() throws Exception {
        // 이용 제한 전에 받은 토큰. 만료 전이라도 바로 막혀야 한다
        String aliceToken = jwtProvider.createAccessToken(alice.getId(), "MEMBER");
        getAs(aliceToken, "/members/me").andExpect(status().isOk());

        changeStatus(alice.getId(), "{\"status\": \"SUSPENDED\"}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(alice.getId()))
                .andExpect(jsonPath("$.status").value("SUSPENDED"));
        assertThat(statusOf(alice)).isEqualTo("SUSPENDED");

        getAs(aliceToken, "/members/me")
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("MEMBER_SUSPENDED"));

        changeStatus(alice.getId(), "{\"status\": \"ACTIVE\"}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ACTIVE"));
        assertThat(statusOf(alice)).isEqualTo("ACTIVE");

        getAs(aliceToken, "/members/me").andExpect(status().isOk());
    }

    @Test
    void suspend_alreadySuspended_isOk() throws Exception {
        changeStatus(alice.getId(), "{\"status\": \"SUSPENDED\"}").andExpect(status().isOk());
        changeStatus(alice.getId(), "{\"status\": \"SUSPENDED\"}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("SUSPENDED"));
    }

    @Test
    void changeStatus_touchesUpdatedAt() throws Exception {
        jdbcTemplate.update("UPDATE members SET updated_at = now() - interval '1 day' WHERE id = ?", alice.getId());
        entityManager.clear();

        changeStatus(alice.getId(), "{\"status\": \"SUSPENDED\"}").andExpect(status().isOk());

        entityManager.flush();
        assertThat(jdbcTemplate.queryForObject(
                "SELECT updated_at > now() - interval '1 hour' FROM members WHERE id = ?", Boolean.class, alice.getId()))
                .isTrue();
    }

    @Test
    void changeStatus_withdrawnMember_returns_409() throws Exception {
        changeStatus(gone.getId(), "{\"status\": \"ACTIVE\"}")
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("MEMBER_STATUS_NOT_CHANGEABLE"));
        assertThat(statusOf(gone)).isEqualTo("WITHDRAWN");
    }

    @Test
    void changeStatus_adminAccount_returns_409() throws Exception {
        // 관리자 계정(자기 자신 포함)은 이용 제한하지 않는다. 실수로 관리자가 모두 막히는 일을 피한다
        changeStatus(admin.getId(), "{\"status\": \"SUSPENDED\"}")
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("MEMBER_STATUS_NOT_CHANGEABLE"));
        assertThat(statusOf(admin)).isEqualTo("ACTIVE");
    }

    @Test
    void changeStatus_toWithdrawnOrMissingOrUnknown_returns_400() throws Exception {
        // 관리자가 고를 수 있는 상태는 ACTIVE·SUSPENDED뿐이다. 탈퇴는 회원 본인만 한다
        changeStatus(alice.getId(), "{\"status\": \"WITHDRAWN\"}")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
        changeStatus(alice.getId(), "{}")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
        changeStatus(alice.getId(), "{\"status\": \"BANNED\"}")
                .andExpect(status().isBadRequest());
        assertThat(statusOf(alice)).isEqualTo("ACTIVE");
    }

    @Test
    void changeStatus_unknownId_returns_404() throws Exception {
        changeStatus(999999999L, "{\"status\": \"SUSPENDED\"}")
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("NOT_FOUND"));
    }

    // ===== 권한 =====

    @Test
    void memberToken_returns_403_onEveryAdminMemberApi() throws Exception {
        String bobToken = jwtProvider.createAccessToken(bob.getId(), "MEMBER");

        getAs(bobToken, "/admin/members")
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("ADMIN_REQUIRED"));
        getAs(bobToken, "/admin/members/" + alice.getId())
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("ADMIN_REQUIRED"));
        mockMvc.perform(patch("/admin/members/" + alice.getId() + "/status")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + bobToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\": \"SUSPENDED\"}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("ADMIN_REQUIRED"));

        assertThat(statusOf(alice)).isEqualTo("ACTIVE");
    }

    @Test
    void withoutToken_returns_401() throws Exception {
        mockMvc.perform(get("/admin/members"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("UNAUTHORIZED"));
    }
}
