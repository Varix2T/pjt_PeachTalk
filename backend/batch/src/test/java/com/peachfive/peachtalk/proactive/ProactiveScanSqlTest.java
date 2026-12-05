package com.peachfive.peachtalk.proactive;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.OffsetDateTime;
import java.time.ZonedDateTime;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

/**
 * IDLE 스캔 SQL(ProactiveScanJobConfig.SCAN_SQL)의 "회원당 하루 1건"을 실제 DB로 확인한다 (설계 3절). DB가 실행 중이어야 한다.
 * 회원마다 대화방 둘: 방 A는 오래전에 대화한 방(스캔 후보), 방 B는 다른 캐릭터와의 방(여기에 계획을 넣는다).
 * 같은 회원에게 오늘 나갈 예정이거나 이미 나간 계획이 있으면 방 A도 후보에서 빠져야 한다.
 */
@SpringBootTest
@Transactional
class ProactiveScanSqlTest {

    @Autowired
    ProactiveProperties properties;

    @Autowired
    JdbcTemplate jdbcTemplate;

    private ProactiveTestData data;
    private ZonedDateTime today;   // 서비스 시간대의 오늘 00:00

    @BeforeEach
    void setUp() {
        data = new ProactiveTestData(jdbcTemplate);
        today = ZonedDateTime.now(properties.zone()).toLocalDate().atStartOfDay(properties.zone());
    }

    private OffsetDateTime noon(int daysFromToday) {
        return today.plusDays(daysFromToday).withHour(12).toOffsetDateTime();
    }

    // 스캔 후보가 될 방 A(30일 전 대화)를 가진 회원. 방 B의 ID도 같이 돌려준다
    private long[] memberWithIdleRoom() {
        long memberId = data.member();
        long roomA = data.conversation(memberId, 0);
        data.message(roomA, "USER", OffsetDateTime.now().minusDays(30));
        long roomB = data.conversation(memberId, 1);
        return new long[] {memberId, roomB};
    }

    private List<Long> scannedMemberIds() {
        String zone = properties.zone().getId();
        return jdbcTemplate.query(ProactiveScanJobConfig.SCAN_SQL, (rs, rowNum) -> rs.getLong("member_id"), zone, zone);
    }

    @Test
    void 같은_회원에게_오늘_나갔거나_나갈_계획이_있으면_제외한다() {
        long[] free = memberWithIdleRoom();
        long[] sentToday = memberWithIdleRoom();
        data.idlePlan(sentToday[1], noon(0), "SENT");
        long[] plannedToday = memberWithIdleRoom();
        data.idlePlan(plannedToday[1], noon(0), "PLANNED");
        long[] schedulePlannedToday = memberWithIdleRoom();
        data.schedulePlan(schedulePlannedToday[1], noon(0));   // 일정 계획도 하루 1건에 들어간다

        assertThat(scannedMemberIds())
                .contains(free[0])
                .doesNotContain(sentToday[0], plannedToday[0], schedulePlannedToday[0]);
    }

    // 관리자가 숨긴 캐릭터의 대화방은 스캔하지 않는다 (S15P31C109-404). 테스트 트랜잭션이라 숨김은 끝나면 되돌려진다
    @Test
    void 숨긴_캐릭터의_대화방은_제외한다() {
        long[] visible = memberWithIdleRoom();
        long hiddenCharacterId = jdbcTemplate.queryForObject("SELECT id FROM characters ORDER BY id LIMIT 1", Long.class);
        jdbcTemplate.update("UPDATE characters SET hidden_at = now() WHERE id = ?", hiddenCharacterId);

        assertThat(scannedMemberIds()).doesNotContain(visible[0]);   // 방 A가 숨긴 캐릭터(0번)의 방

        jdbcTemplate.update("UPDATE characters SET hidden_at = NULL WHERE id = ?", hiddenCharacterId);
        assertThat(scannedMemberIds()).contains(visible[0]);
    }

    @Test
    void 어제_나간_것과_나가지_않은_계획은_세지_않는다() {
        // 계획 행은 방금 만들었으므로(created_at = 지금) 예전 "24시간 안에 만든 계획" 기준이면 모두 제외됐을 회원들이다
        long[] sentYesterday = memberWithIdleRoom();
        data.idlePlan(sentYesterday[1], noon(-1), "SENT");
        long[] canceledToday = memberWithIdleRoom();
        data.idlePlan(canceledToday[1], noon(0), "CANCELED");
        long[] skippedToday = memberWithIdleRoom();
        data.idlePlan(skippedToday[1], noon(0), "SKIPPED");

        assertThat(scannedMemberIds()).contains(sentYesterday[0], canceledToday[0], skippedToday[0]);
    }
}
