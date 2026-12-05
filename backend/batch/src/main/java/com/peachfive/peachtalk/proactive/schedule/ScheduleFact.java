package com.peachfive.peachtalk.proactive.schedule;

import java.time.LocalDate;
import java.time.LocalTime;

/**
 * 기억 모듈이 알려 준 예정 일정 하나 (FastAPI GET /memory/schedules의 facts[] 중 배치가 쓰는 값만).
 * 배치는 일정 내용(content)을 읽지 않는다. 무슨 말을 할지는 FastAPI /proactive가 정한다.
 *
 * @param eventId   일정(사건) ID. 계획의 schedule_id에 저장
 * @param versionId 그 일정의 현재 버전 ID. 계획의 schedule_version에 저장했다가 발송 때 넘겨 최신인지 확인받는다
 * @param eventDate 일정 날짜
 * @param eventTime 일정 시각. 사용자가 시각을 말하지 않았으면 null
 */
public record ScheduleFact(long eventId, long versionId, LocalDate eventDate, LocalTime eventTime) {
}
