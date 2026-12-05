package com.peachfive.peachtalk.proactive;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.Random;
import org.junit.jupiter.api.Test;

/**
 * 보낼 시각 규칙 (설계: backend/docs/proactive-message.md 3절).
 * Spring 없이 순수 Java로 돈다. 랜덤은 생성자로 주입해 테스트에서 고정한다.
 */
class SendTimeRuleTest {

    private static final ZoneId KST = ZoneId.of("Asia/Seoul");
    private static final ZoneOffset PLUS9 = ZoneOffset.ofHours(9);
    private static final LocalTime QUIET_START = LocalTime.of(23, 0);
    private static final LocalTime QUIET_END = LocalTime.of(8, 0);

    // 2026-11-06 12:00 KST. 야간이 아닌 낮 시간
    private static final OffsetDateTime NOW = OffsetDateTime.of(2026, 11, 6, 12, 0, 0, 0, PLUS9);

    /** 항상 최솟값(N시간)을 고르는 랜덤. 결과를 정확히 맞춰 볼 때 쓴다 */
    private static Random alwaysMin() {
        return new Random() {
            @Override
            public int nextInt(int bound) {
                return 0;
            }
        };
    }

    private static SendTimeRule ruleWith(Random random) {
        return new SendTimeRule(QUIET_START, QUIET_END, KST, random);
    }

    @Test
    void 세_번_연속_무응답이면_계획을_만들지_않는다() {
        SendTimeRule rule = ruleWith(alwaysMin());

        Optional<OffsetDateTime> result = rule.decide(NOW.minusHours(10), NOW.minusHours(5), 2, 6, 3, NOW);

        assertThat(result).isEmpty();
    }

    @Test
    void 마지막_시도가_없으면_마지막_메시지_기준으로_N시간을_더한다() {
        SendTimeRule rule = ruleWith(alwaysMin());
        OffsetDateTime lastMessageAt = NOW.minusHours(1);

        Optional<OffsetDateTime> result = rule.decide(lastMessageAt, null, 2, 6, 0, NOW);

        assertThat(result).contains(lastMessageAt.plusHours(2));
    }

    @Test
    void 기준_시각은_마지막_메시지와_마지막_시도_중_늦은_쪽이다() {
        SendTimeRule rule = ruleWith(alwaysMin());
        OffsetDateTime lastMessageAt = NOW.minusHours(10);
        OffsetDateTime lastPlanAt = NOW.minusHours(1);   // 시도가 더 늦다 (SKIPPED 뒤 재스캔 상황)

        Optional<OffsetDateTime> result = rule.decide(lastMessageAt, lastPlanAt, 2, 6, 0, NOW);

        assertThat(result).contains(lastPlanAt.plusHours(2));
    }

    @Test
    void 랜덤_간격은_N시간_이상_M시간_이하다() {
        SendTimeRule rule = ruleWith(new Random());
        OffsetDateTime lastMessageAt = NOW.minusMinutes(30);

        for (int i = 0; i < 300; i++) {
            OffsetDateTime sendAt = rule.decide(lastMessageAt, null, 2, 6, 0, NOW).orElseThrow();
            assertThat(sendAt).isBetween(lastMessageAt.plusHours(2), lastMessageAt.plusHours(6));
        }
    }

    @Test
    void 무응답_1회면_간격_2배_2회면_4배() {
        SendTimeRule rule = ruleWith(alwaysMin());
        OffsetDateTime lastPlanAt = NOW.minusHours(1);

        Optional<OffsetDateTime> once = rule.decide(NOW.minusHours(10), lastPlanAt, 2, 6, 1, NOW);
        Optional<OffsetDateTime> twice = rule.decide(NOW.minusHours(10), lastPlanAt, 2, 6, 2, NOW);

        assertThat(once).contains(lastPlanAt.plusHours(4));
        assertThat(twice).contains(lastPlanAt.plusHours(8));
    }

    @Test
    void 계산한_시각이_이미_지났으면_지금으로_당긴다() {
        SendTimeRule rule = ruleWith(alwaysMin());
        OffsetDateTime lastMessageAt = NOW.minusHours(30);   // 첫 배포·서버 다운 뒤 첫 스캔

        Optional<OffsetDateTime> result = rule.decide(lastMessageAt, null, 2, 6, 0, NOW);

        assertThat(result).contains(NOW);
    }

    @Test
    void 밤_23시_이후에_걸리면_다음날_8시로_미룬다() {
        SendTimeRule rule = ruleWith(alwaysMin());
        OffsetDateTime now = OffsetDateTime.of(2026, 11, 6, 21, 30, 0, 0, PLUS9);
        OffsetDateTime lastMessageAt = now.minusMinutes(10);   // + 2시간 = 23:20

        Optional<OffsetDateTime> result = rule.decide(lastMessageAt, null, 2, 6, 0, now);

        assertThat(result).contains(OffsetDateTime.of(2026, 11, 7, 8, 0, 0, 0, PLUS9));
    }

    @Test
    void 새벽에_걸리면_그날_8시로_미룬다() {
        SendTimeRule rule = ruleWith(alwaysMin());
        OffsetDateTime now = OffsetDateTime.of(2026, 11, 6, 1, 0, 0, 0, PLUS9);
        OffsetDateTime lastMessageAt = now.minusMinutes(10);   // + 2시간 = 02:50

        Optional<OffsetDateTime> result = rule.decide(lastMessageAt, null, 2, 6, 0, now);

        assertThat(result).contains(OffsetDateTime.of(2026, 11, 6, 8, 0, 0, 0, PLUS9));
    }

    @Test
    void 지금으로_당긴_뒤에도_야간이면_8시로_미룬다() {
        SendTimeRule rule = ruleWith(alwaysMin());
        OffsetDateTime now = OffsetDateTime.of(2026, 11, 6, 3, 0, 0, 0, PLUS9);
        OffsetDateTime lastMessageAt = now.minusHours(30);

        Optional<OffsetDateTime> result = rule.decide(lastMessageAt, null, 2, 6, 0, now);

        assertThat(result).contains(OffsetDateTime.of(2026, 11, 6, 8, 0, 0, 0, PLUS9));
    }

    @Test
    void 야간_경계_8시_정각은_야간이_아니다() {
        SendTimeRule rule = ruleWith(alwaysMin());
        OffsetDateTime now = OffsetDateTime.of(2026, 11, 6, 6, 0, 0, 0, PLUS9);
        OffsetDateTime lastMessageAt = now;   // + 2시간 = 08:00

        Optional<OffsetDateTime> result = rule.decide(lastMessageAt, null, 2, 6, 0, now);

        assertThat(result).contains(now.plusHours(2));
    }
}
