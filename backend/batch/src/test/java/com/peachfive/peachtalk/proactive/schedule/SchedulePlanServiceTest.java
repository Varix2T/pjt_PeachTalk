package com.peachfive.peachtalk.proactive.schedule;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.peachfive.peachtalk.proactive.DailyPlanLimit;
import com.peachfive.peachtalk.proactive.ProactiveProperties;
import com.peachfive.peachtalk.proactive.entity.ProactivePlan;
import com.peachfive.peachtalk.proactive.entity.ProactivePlanStatus;
import com.peachfive.peachtalk.proactive.entity.ProactiveTriggerType;
import com.peachfive.peachtalk.proactive.repository.ProactivePlanRepository;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;

/**
 * 일정 기반 계획 만들기 (설계 11절). DB·FastAPI는 전부 가짜(Mockito)라 Spring 없이 돈다.
 * 대상 대화방을 고르는 SQL(수신 끈 회원 제외 등)은 ScheduleScanTargetQueryTest가 실제 DB로 확인한다.
 */
class SchedulePlanServiceTest {

    private static final ZoneOffset PLUS9 = ZoneOffset.ofHours(9);
    private static final LocalDate TODAY = LocalDate.of(2026, 11, 12);
    // 2026-11-12 08:00 KST. 오늘 09:00 일정 계획이 "2시간 안"에 들어오는 시각
    private static final OffsetDateTime NOW = OffsetDateTime.of(2026, 11, 12, 8, 0, 0, 0, PLUS9);
    private static final OffsetDateTime TODAY_9 = OffsetDateTime.of(2026, 11, 12, 9, 0, 0, 0, PLUS9);
    private static final ScheduleScanTarget TARGET = new ScheduleScanTarget(42L, 1L, 2L);

    private final ProactiveProperties properties = new ProactiveProperties(
            LocalTime.of(23, 0), LocalTime.of(8, 0), ZoneId.of("Asia/Seoul"),
            LocalTime.of(9, 0), LocalTime.of(20, 0), Duration.ofHours(2), 30);
    private final ScheduleScanTargetQuery targetQuery = mock(ScheduleScanTargetQuery.class);
    private final ScheduleClient scheduleClient = mock(ScheduleClient.class);
    private final ProactivePlanRepository planRepository = mock(ProactivePlanRepository.class);

    private final SchedulePlanService service = new SchedulePlanService(targetQuery, scheduleClient,
            new ScheduleSendTimeRule(properties.scheduleMorningTime(), properties.scheduleEveningTime(),
                    properties.quietHours()),
            planRepository, new DailyPlanLimit(planRepository, properties), properties);

    @BeforeEach
    void setUp() {
        when(targetQuery.findTargets(30)).thenReturn(List.of(TARGET));
        when(planRepository.findByScheduleIdAndScheduleVersion(anyLong(), anyLong())).thenReturn(List.of());
        when(planRepository.findByConversationIdAndStatus(anyLong(), eq(ProactivePlanStatus.PLANNED)))
                .thenReturn(Optional.empty());
    }

    private void schedules(ScheduleFact... facts) {
        when(scheduleClient.findSchedules(eq(1L), eq(2L), any(), any())).thenReturn(List.of(facts));
    }

    private ProactivePlan savedPlan() {
        ArgumentCaptor<ProactivePlan> captor = ArgumentCaptor.forClass(ProactivePlan.class);
        verify(planRepository).save(captor.capture());
        return captor.getValue();
    }

    private static ProactivePlan previous(ProactivePlanStatus status) {
        ProactivePlan plan = ProactivePlan.forSchedule(42L, TODAY_9.minusHours(1), 100L, 7L);
        if (status == ProactivePlanStatus.SENT) {
            plan.markSent(501L);
        } else if (status == ProactivePlanStatus.SKIPPED) {
            plan.markSkipped();
        } else if (status == ProactivePlanStatus.CANCELED) {
            plan.cancel();
        }
        return plan;
    }

    @Test
    void 오늘_일정이_있으면_9시_SCHEDULE_계획을_만든다() {
        schedules(new ScheduleFact(100L, 7L, TODAY, null));

        int created = service.planAll(NOW);

        assertThat(created).isEqualTo(1);
        ProactivePlan plan = savedPlan();
        assertThat(plan.getConversationId()).isEqualTo(42L);
        assertThat(plan.getTriggerType()).isEqualTo(ProactiveTriggerType.SCHEDULE);
        assertThat(plan.getScheduleId()).isEqualTo(100L);
        assertThat(plan.getScheduleVersion()).isEqualTo(7L);
        assertThat(plan.getSendAt()).isEqualTo(TODAY_9);
        assertThat(plan.getStatus()).isEqualTo(ProactivePlanStatus.PLANNED);
    }

    @Test
    void 일정은_오늘부터_내일까지_조회한다() {
        schedules();

        service.planAll(NOW);

        verify(scheduleClient).findSchedules(1L, 2L, TODAY, TODAY.plusDays(1));
    }

    @Test
    void 보낼_시각이_아직_멀면_만들지_않는다() {
        // 내일 일정 → 내일 09:00. 지금(오늘 08:00)부터 2시간 안이 아니므로 나중 스캔이 만든다
        schedules(new ScheduleFact(100L, 7L, TODAY.plusDays(1), null));

        assertThat(service.planAll(NOW)).isZero();
        verify(planRepository, never()).save(any());
    }

    @Test
    void 같은_일정_버전으로_PLANNED나_SENT가_있으면_다시_만들지_않는다() {
        schedules(new ScheduleFact(100L, 7L, TODAY, null));
        when(planRepository.findByScheduleIdAndScheduleVersion(100L, 7L))
                .thenReturn(List.of(previous(ProactivePlanStatus.SENT)));

        assertThat(service.planAll(NOW)).isZero();
        verify(planRepository, never()).save(any());
    }

    @Test
    void 버전이_바뀐_일정은_새로_계획한다() {
        // 7번 버전으로는 이미 보냈지만 사용자가 일정을 고쳐 8번 버전이 됐다
        schedules(new ScheduleFact(100L, 8L, TODAY, null));
        when(planRepository.findByScheduleIdAndScheduleVersion(100L, 7L))
                .thenReturn(List.of(previous(ProactivePlanStatus.SENT)));

        assertThat(service.planAll(NOW)).isEqualTo(1);
        assertThat(savedPlan().getScheduleVersion()).isEqualTo(8L);
    }

    @Test
    void SKIPPED나_CANCELED로_끝난_일정은_다시_계획한다() {
        schedules(new ScheduleFact(100L, 7L, TODAY, null));
        when(planRepository.findByScheduleIdAndScheduleVersion(100L, 7L))
                .thenReturn(List.of(previous(ProactivePlanStatus.SKIPPED), previous(ProactivePlanStatus.CANCELED)));

        assertThat(service.planAll(NOW)).isEqualTo(1);
    }

    @Test
    void 같은_일정_버전은_세_번까지만_시도한다() {
        schedules(new ScheduleFact(100L, 7L, TODAY, null));
        when(planRepository.findByScheduleIdAndScheduleVersion(100L, 7L))
                .thenReturn(List.of(previous(ProactivePlanStatus.SKIPPED), previous(ProactivePlanStatus.SKIPPED),
                        previous(ProactivePlanStatus.CANCELED)));

        assertThat(service.planAll(NOW)).isZero();
        verify(planRepository, never()).save(any());
    }

    @Test
    void 같은_대화에_IDLE_계획이_잡혀_있으면_취소하고_일정_계획을_넣는다() {
        schedules(new ScheduleFact(100L, 7L, TODAY, null));
        ProactivePlan idle = new ProactivePlan(42L, NOW.plusHours(3), ProactiveTriggerType.IDLE);
        when(planRepository.findByConversationIdAndStatus(42L, ProactivePlanStatus.PLANNED))
                .thenReturn(Optional.of(idle));

        assertThat(service.planAll(NOW)).isEqualTo(1);

        assertThat(idle.getStatus()).isEqualTo(ProactivePlanStatus.CANCELED);
        // 취소를 먼저 DB에 반영해야 새 PLANNED가 "대화방당 PLANNED 1개" 인덱스에 걸리지 않는다
        InOrder order = inOrder(planRepository);
        order.verify(planRepository).saveAndFlush(idle);
        order.verify(planRepository).save(any(ProactivePlan.class));
    }

    // ── 회원당 하루 1건 (캐릭터·트리거 구분 없음, 일정 우선) ──

    // 같은 회원(1번)의 오늘 계획으로 조회되는 것들. 다른 대화방(다른 캐릭터)의 계획도 여기 들어온다
    private void memberPlansToday(ProactivePlan... plans) {
        when(planRepository.findMemberPlans(eq(1L), any(), any(), any())).thenReturn(List.of(plans));
    }

    @Test
    void 하루_1건은_보낼_시각의_서비스_날짜_하루를_PLANNED와_SENT로_센다() {
        schedules(new ScheduleFact(100L, 7L, TODAY, null));

        service.planAll(NOW);

        // 보낼 시각 11/12 09:00 KST → 11/12 00:00 ~ 11/13 00:00 KST
        verify(planRepository).findMemberPlans(1L,
                List.of(ProactivePlanStatus.PLANNED, ProactivePlanStatus.SENT),
                OffsetDateTime.of(2026, 11, 12, 0, 0, 0, 0, PLUS9), OffsetDateTime.of(2026, 11, 13, 0, 0, 0, 0, PLUS9));
    }

    @Test
    void 같은_날_이미_나간_IDLE_메시지가_있으면_일정_계획을_만들지_않는다() {
        schedules(new ScheduleFact(100L, 7L, TODAY, null));
        ProactivePlan idleSent = new ProactivePlan(99L, NOW.minusHours(1), ProactiveTriggerType.IDLE);   // 다른 캐릭터 대화방
        idleSent.markSent(501L);
        memberPlansToday(idleSent);

        assertThat(service.planAll(NOW)).isZero();

        verify(planRepository, never()).save(any());
        verify(planRepository, never()).saveAndFlush(any());
    }

    @Test
    void 다른_대화방의_같은_날_IDLE_계획은_취소하고_일정_계획을_넣는다() {
        schedules(new ScheduleFact(100L, 7L, TODAY, null));
        ProactivePlan otherRoomIdle = new ProactivePlan(99L, NOW.plusHours(5), ProactiveTriggerType.IDLE);
        memberPlansToday(otherRoomIdle);

        assertThat(service.planAll(NOW)).isEqualTo(1);

        assertThat(otherRoomIdle.getStatus()).isEqualTo(ProactivePlanStatus.CANCELED);
        InOrder order = inOrder(planRepository);
        order.verify(planRepository).saveAndFlush(otherRoomIdle);
        order.verify(planRepository).save(any(ProactivePlan.class));
        assertThat(savedPlan().getConversationId()).isEqualTo(42L);
    }

    @Test
    void 같은_날_먼저_잡힌_일정_계획이_있으면_두_번째_일정은_만들지_않는다() {
        schedules(new ScheduleFact(100L, 7L, TODAY, null));
        memberPlansToday(ProactivePlan.forSchedule(99L, TODAY_9, 300L, 1L));   // 다른 캐릭터에게 말한 일정

        assertThat(service.planAll(NOW)).isZero();

        verify(planRepository, never()).save(any());
    }

    @Test
    void 한_회원의_대화방_둘에_같은_날_일정이_있으면_먼저_본_대화방만_만든다() {
        ScheduleScanTarget otherRoom = new ScheduleScanTarget(43L, 1L, 3L);   // 같은 회원, 다른 캐릭터
        when(targetQuery.findTargets(30)).thenReturn(List.of(TARGET, otherRoom));
        schedules(new ScheduleFact(100L, 7L, TODAY, null));
        when(scheduleClient.findSchedules(eq(1L), eq(3L), any(), any()))
                .thenReturn(List.of(new ScheduleFact(200L, 9L, TODAY, null)));
        // 저장한 계획이 뒤따르는 "회원의 오늘 계획" 조회에 보이게 한다 (실제 DB에서 일어나는 일)
        List<ProactivePlan> stored = new ArrayList<>();
        when(planRepository.save(any(ProactivePlan.class))).thenAnswer(invocation -> {
            stored.add(invocation.getArgument(0));
            return invocation.getArgument(0);
        });
        when(planRepository.findMemberPlans(eq(1L), any(), any(), any())).thenAnswer(invocation -> List.copyOf(stored));

        assertThat(service.planAll(NOW)).isEqualTo(1);

        assertThat(stored).extracting(ProactivePlan::getConversationId).containsExactly(42L);
    }

    @Test
    void 같은_대화방의_IDLE_계획은_다른_날_것이어도_취소한다() {
        // 대화방당 PLANNED는 하나(V14 인덱스)라 날짜와 상관없이 비켜야 한다. 회원의 "오늘 계획" 조회에는 안 나온다
        schedules(new ScheduleFact(100L, 7L, TODAY, null));
        ProactivePlan tomorrowIdle = new ProactivePlan(42L, NOW.plusDays(1), ProactiveTriggerType.IDLE);
        when(planRepository.findByConversationIdAndStatus(42L, ProactivePlanStatus.PLANNED))
                .thenReturn(Optional.of(tomorrowIdle));

        assertThat(service.planAll(NOW)).isEqualTo(1);

        assertThat(tomorrowIdle.getStatus()).isEqualTo(ProactivePlanStatus.CANCELED);
    }

    @Test
    void 한_대화방에_일정이_여럿이면_가장_먼저_보낼_것_하나만_만든다() {
        // 오늘 15:00 일정(오늘 09:00 발송)과 내일 07:00 일정(오늘 20:00 발송, 아직 멀다)
        schedules(new ScheduleFact(200L, 9L, TODAY.plusDays(1), LocalTime.of(7, 0)),
                new ScheduleFact(100L, 7L, TODAY, LocalTime.of(15, 0)));

        assertThat(service.planAll(NOW)).isEqualTo(1);
        assertThat(savedPlan().getScheduleId()).isEqualTo(100L);
    }

    @Test
    void 지난_일정은_만들지_않는다() {
        schedules(new ScheduleFact(100L, 7L, TODAY, LocalTime.of(7, 0)));   // 오늘 07:00은 이미 지났다

        assertThat(service.planAll(NOW)).isZero();
    }

    @Test
    void 일정_조회가_실패하면_남은_대화방은_부르지_않고_멈춘다() {
        ScheduleScanTarget second = new ScheduleScanTarget(43L, 5L, 2L);
        when(targetQuery.findTargets(30)).thenReturn(List.of(TARGET, second));
        when(scheduleClient.findSchedules(eq(1L), eq(2L), any(), any()))
                .thenThrow(new ScheduleClientException("실패", null));

        assertThat(service.planAll(NOW)).isZero();

        verify(scheduleClient, never()).findSchedules(eq(5L), anyLong(), any(), any());
        verify(planRepository, never()).save(any());
    }
}
