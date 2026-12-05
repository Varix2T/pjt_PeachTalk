package com.peachfive.peachtalk.proactive;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.peachfive.peachtalk.proactive.entity.ProactivePlan;
import com.peachfive.peachtalk.proactive.entity.ProactiveTriggerType;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.Random;
import org.junit.jupiter.api.Test;
import org.springframework.batch.infrastructure.item.ItemProcessor;

/**
 * IDLE 스캔 Processor (설계 3절). SQL은 "오늘"의 하루 1건만 걸렀으므로,
 * 계산한 보낼 시각의 날짜에 그 회원의 몫이 이미 쓰였으면 계획을 만들지 않는다 (보낼 시각이 내일로 넘어가는 경우).
 */
class ScanTargetProcessorTest {

    private static final long MEMBER_ID = 1L;

    private final DailyPlanLimit dailyPlanLimit = mock(DailyPlanLimit.class);
    private final ItemProcessor<ScanTarget, ProactivePlan> processor = new ProactiveScanJobConfig().scanTargetProcessor(
            new SendTimeRule(LocalTime.of(23, 0), LocalTime.of(8, 0), ZoneId.of("Asia/Seoul"), new Random(0)),
            dailyPlanLimit);
    // 30일 전에 마지막으로 대화한 방. 보낼 시각은 지금(야간이면 아침)으로 당겨진다
    private final ScanTarget target = new ScanTarget(42L, MEMBER_ID, 2L,
            OffsetDateTime.now().minusDays(30), null, 4, 8, 0);

    @Test
    void 보낼_날짜에_회원의_몫이_남아_있으면_IDLE_계획을_만든다() throws Exception {
        when(dailyPlanLimit.isUsed(eq(MEMBER_ID), any())).thenReturn(false);

        ProactivePlan plan = processor.process(target);

        assertThat(plan.getConversationId()).isEqualTo(42L);
        assertThat(plan.getTriggerType()).isEqualTo(ProactiveTriggerType.IDLE);
        verify(dailyPlanLimit).isUsed(MEMBER_ID, plan.getSendAt());   // 오늘이 아니라 계산한 보낼 시각의 날짜로 확인한다
    }

    @Test
    void 보낼_날짜에_회원의_몫이_이미_쓰였으면_계획을_만들지_않는다() throws Exception {
        when(dailyPlanLimit.isUsed(eq(MEMBER_ID), any())).thenReturn(true);

        assertThat(processor.process(target)).isNull();
    }
}
