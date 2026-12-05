package com.peachfive.peachtalk.user;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.peachfive.peachtalk.common.exception.BusinessException;
import com.peachfive.peachtalk.common.exception.ErrorCode;
import com.peachfive.peachtalk.common.security.MemberAccessChecker;
import com.peachfive.peachtalk.user.entity.Member;
import com.peachfive.peachtalk.user.repository.MemberRepository;
import com.peachfive.peachtalk.user.service.MemberAccessService;
import jakarta.persistence.EntityManager;
import java.time.LocalDate;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

// 쓸 수 있는 회원인지 확인 (MemberAccessChecker). 회원 기능과 구독 등 다른 기능이 같은 기준을 쓴다
// @Transactional: 테스트마다 끝나면 DB는 롤백된다
@SpringBootTest
@Transactional
class MemberAccessServiceTest {

    @Autowired private MemberAccessChecker memberAccessChecker;
    @Autowired private MemberAccessService memberAccessService;
    @Autowired private MemberRepository memberRepository;
    @Autowired private JdbcTemplate jdbcTemplate;
    @Autowired private EntityManager entityManager;

    private Member member;

    @BeforeEach
    void createMember() {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        member = memberRepository.saveAndFlush(new Member("access-" + suffix + "@example.com",
                "hashed", "a" + suffix, LocalDate.of(2001, 3, 14), null));
    }

    // 회원 상태를 DB에서 직접 바꾼다. JPA가 기억해 둔 옛 상태를 비워야 새 상태를 읽는다
    private void changeStatus(String sql) {
        jdbcTemplate.update(sql, member.getId());
        entityManager.clear();
    }

    private static ErrorCode errorCodeOf(Throwable e) {
        return ((BusinessException) e).getErrorCode();
    }

    @Test
    void checker_isImplementedByUserService() {
        assertThat(memberAccessChecker).isInstanceOf(MemberAccessService.class);
    }

    @Test
    void activeMember_passes() {
        assertThatCode(() -> memberAccessChecker.checkUsable(member.getId())).doesNotThrowAnyException();
        assertThat(memberAccessService.getUsableMember(member.getId()).getId()).isEqualTo(member.getId());
    }

    @Test
    void suspendedMember_is403() {
        changeStatus("UPDATE members SET status = 'SUSPENDED' WHERE id = ?");

        assertThatThrownBy(() -> memberAccessChecker.checkUsable(member.getId()))
                .isInstanceOf(BusinessException.class)
                .satisfies(e -> assertThat(errorCodeOf(e)).isEqualTo(ErrorCode.MEMBER_SUSPENDED));
    }

    @Test
    void withdrawnMember_is401() {
        changeStatus("UPDATE members SET status = 'WITHDRAWN', withdrawn_at = now() WHERE id = ?");

        assertThatThrownBy(() -> memberAccessChecker.checkUsable(member.getId()))
                .isInstanceOf(BusinessException.class)
                .satisfies(e -> assertThat(errorCodeOf(e)).isEqualTo(ErrorCode.UNAUTHORIZED));
    }

    @Test
    void unknownMember_is401() {
        assertThatThrownBy(() -> memberAccessChecker.checkUsable(Long.MAX_VALUE))
                .isInstanceOf(BusinessException.class)
                .satisfies(e -> assertThat(errorCodeOf(e)).isEqualTo(ErrorCode.UNAUTHORIZED));
    }

    // ===== 관리자 확인 (checkAdmin, S15P31C109-329) =====

    @Test
    void checkAdmin_adminMember_passes() {
        changeStatus("UPDATE members SET role = 'ADMIN' WHERE id = ?");

        assertThatCode(() -> memberAccessChecker.checkAdmin(member.getId())).doesNotThrowAnyException();
    }

    @Test
    void checkAdmin_normalMember_is403AdminRequired() {
        assertThatThrownBy(() -> memberAccessChecker.checkAdmin(member.getId()))
                .isInstanceOf(BusinessException.class)
                .satisfies(e -> assertThat(errorCodeOf(e)).isEqualTo(ErrorCode.ADMIN_REQUIRED));
    }

    @Test
    void checkAdmin_suspendedAdmin_is403MemberSuspended() {
        // 이용 제한이 역할보다 먼저다
        changeStatus("UPDATE members SET role = 'ADMIN', status = 'SUSPENDED' WHERE id = ?");

        assertThatThrownBy(() -> memberAccessChecker.checkAdmin(member.getId()))
                .isInstanceOf(BusinessException.class)
                .satisfies(e -> assertThat(errorCodeOf(e)).isEqualTo(ErrorCode.MEMBER_SUSPENDED));
    }

    @Test
    void checkAdmin_withdrawnAdmin_is401() {
        changeStatus("UPDATE members SET role = 'ADMIN', status = 'WITHDRAWN', withdrawn_at = now() WHERE id = ?");

        assertThatThrownBy(() -> memberAccessChecker.checkAdmin(member.getId()))
                .isInstanceOf(BusinessException.class)
                .satisfies(e -> assertThat(errorCodeOf(e)).isEqualTo(ErrorCode.UNAUTHORIZED));
    }
}
