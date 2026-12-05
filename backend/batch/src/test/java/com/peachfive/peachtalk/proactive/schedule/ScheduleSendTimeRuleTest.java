package com.peachfive.peachtalk.proactive.schedule;

import static org.assertj.core.api.Assertions.assertThat;

import com.peachfive.peachtalk.proactive.QuietHours;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;

/**
 * 일정 기반 보낼 시각 규칙 (설계: backend/docs/proactive-message.md 11절). Spring 없이 순수 Java로 돈다.
 */
class ScheduleSendTimeRuleTest {

    private static final ZoneOffset PLUS9 = ZoneOffset.ofHours(9);
    private static final LocalDate EVENT_DATE = LocalDate.of(2026, 11, 12);

    private final ScheduleSendTimeRule rule = new ScheduleSendTimeRule(LocalTime.of(9, 0), LocalTime.of(20, 0),
            new QuietHours(LocalTime.of(23, 0), LocalTime.of(8, 0), ZoneId.of("Asia/Seoul")));

    private static OffsetDateTime kst(int day, int hour, int minute) {
        return OffsetDateTime.of(2026, 11, day, hour, minute, 0, 0, PLUS9);
    }

    @Test
    void 시각_없는_일정은_당일_9시에_보낸다() {
        assertThat(rule.decide(EVENT_DATE, null, kst(11, 14, 0))).contains(kst(12, 9, 0));
    }

    @Test
    void 시각_있는_일정도_그날_아침_한_번만_보낸다() {
        assertThat(rule.decide(EVENT_DATE, LocalTime.of(15, 0), kst(11, 14, 0))).contains(kst(12, 9, 0));
    }

    @Test
    void 일정_시각이_9시보다_이르면_전날_20시에_보낸다() {
        assertThat(rule.decide(EVENT_DATE, LocalTime.of(7, 30), kst(11, 14, 0))).contains(kst(11, 20, 0));
    }

    @Test
    void 일정_시각이_9시_정각이어도_전날_20시에_보낸다() {
        // 09:00에 보내면 일정과 동시에 도착하므로 이른 일정으로 본다
        assertThat(rule.decide(EVENT_DATE, LocalTime.of(9, 0), kst(11, 14, 0))).contains(kst(11, 20, 0));
    }

    @Test
    void 보낼_시각이_이미_지났으면_지금으로_당긴다() {
        // 당일 11시에야 스캔: 09:00은 지났고 일정(15:00)은 아직이다
        OffsetDateTime now = kst(12, 11, 0);

        assertThat(rule.decide(EVENT_DATE, LocalTime.of(15, 0), now)).contains(now);
    }

    @Test
    void 지금으로_당겼는데_야간이면_아침으로_미룬다() {
        // 전날 23:30 스캔, 일정은 당일 08:30 → 전날 20:00은 지남 → 지금(야간) → 당일 08:00 (일정 전이라 보낸다)
        assertThat(rule.decide(EVENT_DATE, LocalTime.of(8, 30), kst(11, 23, 30))).contains(kst(12, 8, 0));
    }

    @Test
    void 야간으로_미룬_시각이_일정_뒤면_계획을_만들지_않는다() {
        assertThat(rule.decide(EVENT_DATE, LocalTime.of(7, 30), kst(11, 23, 30))).isEmpty();
    }

    @Test
    void 일정_시각이_지났으면_계획을_만들지_않는다() {
        assertThat(rule.decide(EVENT_DATE, LocalTime.of(15, 0), kst(12, 15, 30))).isEmpty();
    }

    @Test
    void 시각_없는_일정은_당일_야간_전까지_보낼_수_있다() {
        OffsetDateTime evening = kst(12, 22, 0);

        assertThat(rule.decide(EVENT_DATE, null, evening)).contains(evening);
        // 23시 이후면 다음날 아침으로 밀려 일정 날짜가 지나므로 만들지 않는다
        assertThat(rule.decide(EVENT_DATE, null, kst(12, 23, 10))).isEmpty();
    }

    @Test
    void 날짜가_지난_일정은_계획을_만들지_않는다() {
        assertThat(rule.decide(EVENT_DATE, null, kst(13, 10, 0))).isEmpty();
    }
}
