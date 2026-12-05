package com.peachfive.peachtalk.proactive.schedule;

/** 일정 조회 실패 (연결 실패·시간 초과·오류 응답). 스캔이 잡아 이번 회차의 일정 계획을 멈춘다 */
public class ScheduleClientException extends RuntimeException {

    public ScheduleClientException(String message, Throwable cause) {
        super(message, cause);
    }
}
