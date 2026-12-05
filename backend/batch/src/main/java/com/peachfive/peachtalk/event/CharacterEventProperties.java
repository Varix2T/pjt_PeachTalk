package com.peachfive.peachtalk.event;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 캐릭터 이벤트 메시지 발송 설정 (application.properties의 peachtalk.event.*, S15P31C109-418).
 * 발송 주기(send-cron)는 스케줄러가 직접 읽는다.
 *
 * @param lockMaxAttempts 대화방 잠금을 못 잡았을 때 다시 시도할 최대 횟수(매분 1번). 넘으면 그 회원에게는 보내지 않는다(FAILED)
 */
@ConfigurationProperties(prefix = "peachtalk.event")
public record CharacterEventProperties(int lockMaxAttempts) {
}
