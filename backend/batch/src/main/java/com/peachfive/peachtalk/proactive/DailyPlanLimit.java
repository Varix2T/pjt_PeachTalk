package com.peachfive.peachtalk.proactive;

import com.peachfive.peachtalk.proactive.entity.ProactivePlan;
import com.peachfive.peachtalk.proactive.entity.ProactivePlanStatus;
import com.peachfive.peachtalk.proactive.repository.ProactivePlanRepository;
import java.time.OffsetDateTime;
import java.time.ZonedDateTime;
import java.util.List;
import org.springframework.stereotype.Component;

/**
 * 선제발화는 회원당 하루 1건 (설계: backend/docs/proactive-message.md 3절·11절).
 * 캐릭터(대화방)·트리거(IDLE·SCHEDULE)를 가리지 않고 센다.
 *  - "하루" = 보낼 시각(send_at)의 서비스 날짜 (peachtalk.proactive.zone 기준 00:00 ~ 다음날 00:00).
 *    만든 시각(created_at)으로 세면 야간에 만들어 다음날 아침으로 미룬 계획 뒤, 같은 날 저녁에 한 건이 더 나갈 수 있다
 *  - 세는 계획 = PLANNED(나갈 예정)·SENT(나감). SKIPPED·CANCELED는 메시지가 나가지 않았으므로 세지 않는다
 */
@Component
public class DailyPlanLimit {

    private static final List<ProactivePlanStatus> COUNTED = List.of(ProactivePlanStatus.PLANNED, ProactivePlanStatus.SENT);

    private final ProactivePlanRepository planRepository;
    private final ProactiveProperties properties;

    public DailyPlanLimit(ProactivePlanRepository planRepository, ProactiveProperties properties) {
        this.planRepository = planRepository;
        this.properties = properties;
    }

    /** 이 회원에게 sendAt과 같은 날 나갈 예정이거나 이미 나간 계획 (모든 대화방) */
    public List<ProactivePlan> plansOnSameDay(long memberId, OffsetDateTime sendAt) {
        ZonedDateTime dayStart = sendAt.atZoneSameInstant(properties.zone()).toLocalDate().atStartOfDay(properties.zone());
        return planRepository.findMemberPlans(memberId, COUNTED,
                dayStart.toOffsetDateTime(), dayStart.plusDays(1).toOffsetDateTime());
    }

    /** sendAt과 같은 날 이 회원의 몫을 이미 썼는가 */
    public boolean isUsed(long memberId, OffsetDateTime sendAt) {
        return !plansOnSameDay(memberId, sendAt).isEmpty();
    }
}
