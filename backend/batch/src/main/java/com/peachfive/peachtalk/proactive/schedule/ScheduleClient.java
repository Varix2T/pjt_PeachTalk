package com.peachfive.peachtalk.proactive.schedule;

import java.time.LocalDate;
import java.util.List;

/**
 * 기억 모듈의 일정 조회(FastAPI GET /memory/schedules, S15P31C109-81) 클라이언트.
 * 구현체는 설정 peachtalk.ai.schedule-client 값으로 하나만 등록된다 (fake: FakeScheduleClient, fastapi: FastApiScheduleClient).
 * ProactiveAiClient와 같은 방식이며, 실패는 ScheduleClientException으로 던진다.
 */
public interface ScheduleClient {

    /** 회원 × 캐릭터의 [from, to] 기간(양 끝 포함) 예정 일정. 없으면 빈 목록 */
    List<ScheduleFact> findSchedules(long userId, long characterId, LocalDate from, LocalDate to);
}
