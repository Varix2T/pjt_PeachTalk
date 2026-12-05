package com.peachfive.peachtalk.proactive.schedule;

import com.peachfive.peachtalk.proactive.QuietHours;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.util.Optional;

/**
 * 일정 기반(SCHEDULE) 선제발화의 보낼 시각 규칙 (설계: backend/docs/proactive-message.md 11절).
 * SendTimeRule처럼 Spring에 기대지 않는 순수 클래스다.
 *
 * 보낼 시각 = 일정 당일 아침(morningTime, 기본 09:00). 시각이 있는 일정도 그날 아침 한 번만
 *   단, 일정 시각이 아침 시각 이전(같은 시각 포함)이면 전날 저녁(eveningTime, 기본 20:00)
 *   단, 보낼 시각 < now 면 보낼 시각 = now (일정을 늦게 말했거나 스캔이 늦은 경우)
 *   단, 야간이면 아침으로 미룸 (IDLE과 같은 QuietHours)
 *   단, 그렇게 정한 시각이 일정 시작(시각 없으면 그날 끝) 이후면 계획 없음. 지난 일정에 말을 걸지 않는다
 */
public class ScheduleSendTimeRule {

    private final LocalTime morningTime;
    private final LocalTime eveningTime;
    private final QuietHours quietHours;

    public ScheduleSendTimeRule(LocalTime morningTime, LocalTime eveningTime, QuietHours quietHours) {
        this.morningTime = morningTime;
        this.eveningTime = eveningTime;
        this.quietHours = quietHours;
    }

    /**
     * @param eventDate 일정 날짜
     * @param eventTime 일정 시각. 없으면 null
     * @param now       스캔 시각
     * @return 보낼 시각. 보내기 전에 일정이 지나가면 empty
     */
    public Optional<OffsetDateTime> decide(LocalDate eventDate, LocalTime eventTime, OffsetDateTime now) {
        boolean beforeMorning = eventTime != null && !eventTime.isAfter(morningTime);
        LocalDateTime planned = beforeMorning
                ? eventDate.minusDays(1).atTime(eveningTime)
                : eventDate.atTime(morningTime);
        OffsetDateTime sendAt = toOffset(planned);
        if (sendAt.isBefore(now)) {
            sendAt = now;
        }
        sendAt = quietHours.postpone(sendAt);

        LocalDateTime eventStart = eventTime != null ? eventDate.atTime(eventTime) : eventDate.plusDays(1).atStartOfDay();
        if (!sendAt.isBefore(toOffset(eventStart))) {
            return Optional.empty();
        }
        return Optional.of(sendAt);
    }

    private OffsetDateTime toOffset(LocalDateTime local) {
        return local.atZone(quietHours.zone()).toOffsetDateTime();
    }
}
