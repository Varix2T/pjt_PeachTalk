package com.peachfive.peachtalk.proactive;

import static org.assertj.core.api.Assertions.assertThat;

import com.peachfive.peachtalk.proactive.entity.ProactivePlan;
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
 * 회원당 하루 1건을 세는 조회를 실제 DB로 확인한다 (설계 3절·11절). DB가 실행 중이어야 한다.
 * "하루"는 서비스 시간대(peachtalk.proactive.zone) 날짜이고, 회원의 모든 대화방에서 PLANNED·SENT만 센다.
 */
@SpringBootTest
@Transactional
class DailyPlanLimitTest {

    @Autowired
    DailyPlanLimit dailyPlanLimit;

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

    private OffsetDateTime at(int daysFromToday, int hour, int minute) {
        return today.plusDays(daysFromToday).withHour(hour).withMinute(minute).toOffsetDateTime();
    }

    @Test
    void 같은_날_회원의_모든_대화방에서_PLANNED와_SENT만_센다() {
        long memberId = data.member();
        long roomA = data.conversation(memberId, 0);
        long roomB = data.conversation(memberId, 1);   // 같은 회원, 다른 캐릭터
        data.idlePlan(roomB, at(0, 0, 30), "SENT");        // 오늘 00:30 (UTC로는 어제) → 센다
        data.schedulePlan(roomA, at(0, 23, 30));           // 오늘 23:30 PLANNED → 센다
        data.idlePlan(roomB, at(0, 12, 0), "CANCELED");    // 나가지 않은 것은 세지 않는다
        data.idlePlan(roomB, at(0, 13, 0), "SKIPPED");
        data.idlePlan(roomA, at(-1, 23, 30), "SENT");      // 어제
        data.idlePlan(roomB, at(1, 0, 30), "PLANNED");     // 내일
        long otherMemberRoom = data.conversation(data.member(), 0);
        data.idlePlan(otherMemberRoom, at(0, 12, 0), "SENT");   // 다른 회원

        List<ProactivePlan> counted = dailyPlanLimit.plansOnSameDay(memberId, at(0, 9, 0));

        assertThat(counted).extracting(ProactivePlan::getConversationId).containsExactlyInAnyOrder(roomA, roomB);
        assertThat(counted).extracting(ProactivePlan::getSendAt)
                .allSatisfy(sendAt -> assertThat(sendAt.toInstant())
                        .isBetween(at(0, 0, 0).toInstant(), at(0, 23, 59).toInstant()));
    }

    @Test
    void 날짜마다_따로_센다() {
        long memberId = data.member();
        data.idlePlan(data.conversation(memberId, 0), at(1, 8, 0), "PLANNED");   // 내일 아침으로 미뤄진 계획

        assertThat(dailyPlanLimit.isUsed(memberId, at(0, 20, 0))).isFalse();   // 오늘 몫은 남아 있다
        assertThat(dailyPlanLimit.isUsed(memberId, at(1, 20, 0))).isTrue();    // 내일 저녁에 한 건 더는 안 된다
        assertThat(dailyPlanLimit.isUsed(memberId, at(2, 9, 0))).isFalse();
    }
}
