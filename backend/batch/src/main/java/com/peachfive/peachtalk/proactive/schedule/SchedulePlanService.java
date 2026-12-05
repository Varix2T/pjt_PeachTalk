package com.peachfive.peachtalk.proactive.schedule;

import com.peachfive.peachtalk.proactive.DailyPlanLimit;
import com.peachfive.peachtalk.proactive.ProactiveProperties;
import com.peachfive.peachtalk.proactive.entity.ProactivePlan;
import com.peachfive.peachtalk.proactive.entity.ProactivePlanStatus;
import com.peachfive.peachtalk.proactive.entity.ProactiveTriggerType;
import com.peachfive.peachtalk.proactive.repository.ProactivePlanRepository;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.stream.Stream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * 일정 기반(SCHEDULE) 선제발화 계획을 만든다 (설계: backend/docs/proactive-message.md 11절).
 * 1. 대상 대화방 조회 (ScheduleScanTargetQuery: 수신 켠 활성 회원, 최근 대화, 일정 계획 없음)
 * 2. 대화방마다 일정 API(ScheduleClient)로 오늘~내일 예정 일정 조회
 * 3. 일정마다 보낼 시각 계산(ScheduleSendTimeRule) → 곧 보낼 것(plan-ahead 안)만, 같은 일정·버전으로 이미 만든 것은 제외
 * 4. 대화방당 가장 이른 것 하나를 PLANNED로 저장. 단 회원당 하루 1건(DailyPlanLimit)이라 같은 회원에게 그날 이미 나갔거나
 *    일정 계획이 잡혀 있으면 만들지 않고, IDLE 계획이 잡혀 있으면 취소하고 넣는다 (일정 우선)
 * 트랜잭션은 이 메서드를 부르는 Tasklet 스텝이 건다 (스캔 1번 = 트랜잭션 1개).
 */
@Service
public class SchedulePlanService {

    private static final Logger log = LoggerFactory.getLogger(SchedulePlanService.class);
    // 같은 일정·버전으로 시도하는 최대 횟수. SKIPPED(기억 처리 중 등)·CANCELED(대화 중 등)면 다음 스캔이 다시 계획하는데,
    // FastAPI가 계속 "할 말 없음"으로 답하는 일정을 매시간 다시 부르지 않게 막는다
    static final int MAX_ATTEMPTS = 3;

    private final ScheduleScanTargetQuery targetQuery;
    private final ScheduleClient scheduleClient;
    private final ScheduleSendTimeRule sendTimeRule;
    private final ProactivePlanRepository planRepository;
    private final DailyPlanLimit dailyPlanLimit;
    private final ProactiveProperties properties;

    public SchedulePlanService(ScheduleScanTargetQuery targetQuery, ScheduleClient scheduleClient,
                               ScheduleSendTimeRule sendTimeRule, ProactivePlanRepository planRepository,
                               DailyPlanLimit dailyPlanLimit, ProactiveProperties properties) {
        this.targetQuery = targetQuery;
        this.scheduleClient = scheduleClient;
        this.sendTimeRule = sendTimeRule;
        this.planRepository = planRepository;
        this.dailyPlanLimit = dailyPlanLimit;
        this.properties = properties;
    }

    /** @return 새로 만든 계획 수 */
    public int planAll(OffsetDateTime now) {
        OffsetDateTime horizon = now.plus(properties.schedulePlanAhead());
        // 조회 기간: 오늘 ~ (곧 보낼 범위의 다음날). 다음날까지 보는 이유는 이른 일정을 전날 저녁에 보내기 때문이다
        LocalDate from = now.atZoneSameInstant(properties.zone()).toLocalDate();
        LocalDate to = horizon.atZoneSameInstant(properties.zone()).toLocalDate().plusDays(1);

        int created = 0;
        for (ScheduleScanTarget target : targetQuery.findTargets(properties.scheduleRecentDays())) {
            List<ScheduleFact> facts;
            try {
                facts = scheduleClient.findSchedules(target.memberId(), target.characterId(), from, to);
            } catch (ScheduleClientException e) {
                // FastAPI가 죽었으면 남은 대화방도 실패한다. 대화방 수만큼 기다리지 않고 이번 회차를 멈춘다 (다음 스캔이 다시 본다)
                log.warn("일정 조회 실패로 이번 스캔의 일정 계획을 멈춤: conversation={}, 만든 계획={}",
                        target.conversationId(), created);
                break;
            }
            Optional<ProactivePlan> plan = choose(target, facts, now, horizon);
            if (plan.isPresent() && makeRoom(target, plan.get().getSendAt())) {
                planRepository.save(plan.get());
                created++;
                log.info("일정 기반 선제발화 계획: conversation={}, event={}, version={}, sendAt={}",
                        target.conversationId(), plan.get().getScheduleId(), plan.get().getScheduleVersion(),
                        plan.get().getSendAt());
            }
        }
        return created;
    }

    // 이 대화방의 일정 중 지금 계획할 것 하나. 보낼 시각이 가장 이른 것을 고른다
    private Optional<ProactivePlan> choose(ScheduleScanTarget target, List<ScheduleFact> facts,
                                           OffsetDateTime now, OffsetDateTime horizon) {
        return facts.stream()
                .flatMap(fact -> sendTimeRule.decide(fact.eventDate(), fact.eventTime(), now)
                        .filter(sendAt -> !sendAt.isAfter(horizon))   // 아직 멀었으면 나중 스캔이 만든다
                        .filter(sendAt -> canPlan(fact))
                        .map(sendAt -> ProactivePlan.forSchedule(
                                target.conversationId(), sendAt, fact.eventId(), fact.versionId()))
                        .stream())
                .min(Comparator.comparing(ProactivePlan::getSendAt));
    }

    // 같은 일정·버전으로 살아 있거나(PLANNED) 이미 보낸(SENT) 계획이 있으면 만들지 않는다. 나머지는 MAX_ATTEMPTS번까지 다시 시도
    private boolean canPlan(ScheduleFact fact) {
        List<ProactivePlan> previous = planRepository.findByScheduleIdAndScheduleVersion(fact.eventId(), fact.versionId());
        boolean active = previous.stream().anyMatch(plan ->
                plan.getStatus() == ProactivePlanStatus.PLANNED || plan.getStatus() == ProactivePlanStatus.SENT);
        return !active && previous.size() < MAX_ATTEMPTS;
    }

    // 새 일정 계획이 들어갈 자리가 있는지 보고, 비켜 줄 IDLE 계획은 취소한다. 걸리는 계획은 두 종류다.
    //  - 회원당 하루 1건: 같은 회원(모든 대화방)에게 sendAt과 같은 날 나갈 예정(PLANNED)이거나 이미 나간(SENT) 계획
    //  - 대화방당 PLANNED 1개(V14 인덱스): 같은 대화방의 PLANNED. 이건 날짜와 상관없이 비켜야 INSERT가 된다
    // 이미 나간 것(SENT)이나 먼저 잡힌 일정 계획이 있으면 만들지 않는다 (계획을 만들지 않으므로 시도 횟수에도 들어가지 않는다).
    // IDLE PLANNED뿐이면 취소하고 넣는다 (일정 우선). 취소를 바로 DB에 반영(flush)해야 뒤따르는 INSERT가 고유 인덱스에 걸리지 않는다
    private boolean makeRoom(ScheduleScanTarget target, OffsetDateTime sendAt) {
        List<ProactivePlan> inTheWay = Stream.concat(
                        dailyPlanLimit.plansOnSameDay(target.memberId(), sendAt).stream(),
                        planRepository.findByConversationIdAndStatus(
                                target.conversationId(), ProactivePlanStatus.PLANNED).stream())
                .distinct()   // 같은 대화방의 오늘 PLANNED는 양쪽에 다 나온다
                .toList();
        Optional<ProactivePlan> blocker = inTheWay.stream()
                .filter(plan -> plan.getStatus() == ProactivePlanStatus.SENT
                        || plan.getTriggerType() == ProactiveTriggerType.SCHEDULE)
                .findFirst();
        if (blocker.isPresent()) {
            log.info("일정 계획 건너뜀(회원당 하루 1건): conversation={}, 먼저 있는 계획={}({} {})",
                    target.conversationId(), blocker.get().getId(), blocker.get().getTriggerType(),
                    blocker.get().getStatus());
            return false;
        }
        for (ProactivePlan idle : inTheWay) {
            idle.cancel();
            planRepository.saveAndFlush(idle);
            log.info("일정 계획을 넣기 위해 IDLE 계획 취소: plan={}, conversation={}", idle.getId(), idle.getConversationId());
        }
        return true;
    }
}
