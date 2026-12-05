package com.peachfive.peachtalk.proactive;

import java.time.Duration;
import java.time.LocalTime;
import java.time.ZoneId;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 선제발화 설정 (application.properties의 peachtalk.proactive.*).
 *
 * @param quietStart          야간 시작. 이 시각 이후로 계산된 선제발화는 다음날 quietEnd로 미룬다
 * @param quietEnd            야간 끝(아침). 이 시각 전으로 계산되면 그날 quietEnd로 미룬다
 * @param zone                야간·일정 날짜 판단 기준 시간대
 * @param scheduleMorningTime 일정 기반(321): 일정 당일 말을 거는 시각 (기본 09:00)
 * @param scheduleEveningTime 일정 기반: 일정이 아침 시각보다 이르면 전날 이 시각에 말을 건다 (기본 20:00)
 * @param schedulePlanAhead   일정 기반: 보낼 시각이 지금부터 이 시간 안으로 들어왔을 때만 계획을 만든다 (기본 2시간).
 *                            스캔 주기(1시간)보다 길어야 한다
 * @param scheduleRecentDays  일정 기반: 최근 이 일수 안에 사용자 메시지가 있는 대화방만 일정을 조회한다 (기본 30일)
 */
@ConfigurationProperties(prefix = "peachtalk.proactive")
public record ProactiveProperties(LocalTime quietStart, LocalTime quietEnd, ZoneId zone,
                                  LocalTime scheduleMorningTime, LocalTime scheduleEveningTime,
                                  Duration schedulePlanAhead, int scheduleRecentDays) {

    public QuietHours quietHours() {
        return new QuietHours(quietStart, quietEnd, zone);
    }
}
