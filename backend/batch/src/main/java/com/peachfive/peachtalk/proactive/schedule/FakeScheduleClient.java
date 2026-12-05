package com.peachfive.peachtalk.proactive.schedule;

import java.time.LocalDate;
import java.util.List;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

// FastAPI 없이 일정 계획 흐름을 확인할 때 쓰는 가짜 일정. peachtalk.ai.schedule-client=fake 이거나 값이 없으면 등록된다
// 기본은 일정 없음(빈 목록). peachtalk.proactive.fake-schedule-days-ahead=0 이면 오늘, 1 이면 내일 날짜의
// 시각 없는 일정 하나를 조회 기간 안에 있을 때 돌려준다
@Component
@ConditionalOnProperty(name = "peachtalk.ai.schedule-client", havingValue = "fake", matchIfMissing = true)
public class FakeScheduleClient implements ScheduleClient {

    private final Integer daysAhead;   // null이면 일정 없음

    public FakeScheduleClient(@Value("${peachtalk.proactive.fake-schedule-days-ahead:}") Integer daysAhead) {
        this.daysAhead = daysAhead;
    }

    @Override
    public List<ScheduleFact> findSchedules(long userId, long characterId, LocalDate from, LocalDate to) {
        if (daysAhead == null) {
            return List.of();
        }
        LocalDate eventDate = from.plusDays(daysAhead);
        if (eventDate.isAfter(to)) {
            return List.of();
        }
        // 회원·캐릭터마다 다른 가짜 일정 ID (같은 ID면 "같은 일정·버전은 한 번만" 규칙에 걸려 한 대화방만 계획된다)
        long eventId = userId * 1000 + characterId;
        return List.of(new ScheduleFact(eventId, eventId, eventDate, null));
    }
}
