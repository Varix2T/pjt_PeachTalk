package com.peachfive.peachtalk.user;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.peachfive.peachtalk.user.entity.Member;
import com.peachfive.peachtalk.user.entity.MemberStatus;
import com.peachfive.peachtalk.user.repository.MemberRepository;
import jakarta.persistence.EntityManager;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

// Member.withdraw(): 상태·탈퇴 시각·사유가 바뀌고, 그대로 DB에 저장되는지 (DB 제약 ck_members_withdrawn·ck_members_withdrawal_reason)
// API 흐름(비밀번호·구독 확인, 이미지·토큰 정리)은 MemberWithdrawTest에서 확인한다
// @Transactional: 테스트가 끝나면 DB는 롤백된다
@SpringBootTest
@Transactional
class MemberWithdrawEntityTest {

    @Autowired private MemberRepository memberRepository;
    @Autowired private JdbcTemplate jdbcTemplate;
    @Autowired private EntityManager entityManager;

    private Member createMember() {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        return memberRepository.saveAndFlush(new Member("withdraw-entity-" + suffix + "@example.com",
                "hashed", "w" + suffix, LocalDate.of(2001, 3, 14), "안녕"));
    }

    // JPA를 거치지 않고 DB에 실제로 들어간 값을 읽는다
    private Map<String, Object> selectRow(Long memberId) {
        return jdbcTemplate.queryForMap(
                "SELECT status, withdrawn_at, withdrawal_reason FROM members WHERE id = ?", memberId);
    }

    @Test
    void withdraw_setsStatusTimeAndReason_andIsSavedToDb() {
        Member member = createMember();
        OffsetDateTime before = OffsetDateTime.now().truncatedTo(java.time.temporal.ChronoUnit.MICROS);

        member.withdraw("  서비스를 잘 쓰지 않아요  ");
        memberRepository.saveAndFlush(member);

        assertThat(member.isWithdrawn()).isTrue();
        assertThat(member.getStatus()).isEqualTo(MemberStatus.WITHDRAWN);
        assertThat(member.getWithdrawnAt()).isAfterOrEqualTo(before);
        assertThat(member.getWithdrawalReason()).isEqualTo("서비스를 잘 쓰지 않아요");

        Map<String, Object> row = selectRow(member.getId());
        assertThat(row.get("status")).isEqualTo("WITHDRAWN");
        assertThat(row.get("withdrawn_at")).isNotNull();
        assertThat(row.get("withdrawal_reason")).isEqualTo("서비스를 잘 쓰지 않아요");
    }

    @Test
    void withdraw_withoutReason_savesNullReason() {
        Member member = createMember();

        member.withdraw(null);
        memberRepository.saveAndFlush(member);

        assertThat(selectRow(member.getId()).get("withdrawal_reason")).isNull();
    }

    @Test
    void withdraw_withBlankReason_savesNullReason() {
        Member member = createMember();

        member.withdraw("   ");
        memberRepository.saveAndFlush(member);

        assertThat(member.getWithdrawalReason()).isNull();
        assertThat(selectRow(member.getId()).get("withdrawal_reason")).isNull();
    }

    @Test
    void suspendedMember_canWithdraw() {
        Member created = createMember();
        jdbcTemplate.update("UPDATE members SET status = 'SUSPENDED' WHERE id = ?", created.getId());
        entityManager.clear(); // JDBC로 바꾼 상태를 JPA가 다시 읽게 한다
        Member suspended = memberRepository.findById(created.getId()).orElseThrow();
        assertThat(suspended.isSuspended()).isTrue();

        suspended.withdraw(null);
        memberRepository.saveAndFlush(suspended);

        assertThat(selectRow(suspended.getId()).get("status")).isEqualTo("WITHDRAWN");
    }

    @Test
    void withdraw_twice_throws_andKeepsFirstValues() {
        Member member = createMember();
        member.withdraw("처음 사유");
        OffsetDateTime firstWithdrawnAt = member.getWithdrawnAt();

        assertThatThrownBy(() -> member.withdraw("두 번째 사유"))
                .isInstanceOf(IllegalStateException.class);
        assertThat(member.getWithdrawnAt()).isEqualTo(firstWithdrawnAt);
        assertThat(member.getWithdrawalReason()).isEqualTo("처음 사유");
    }
}
