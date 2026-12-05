package com.peachfive.peachtalk.proactive;

import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;

/**
 * 야간 규칙: 야간에 걸린 선제발화는 아침으로 미룬다. IDLE(SendTimeRule)·SCHEDULE(ScheduleSendTimeRule)이 같이 쓴다.
 *
 * @param start 야간 시작 (예: 23:00)
 * @param end   야간 끝 = 아침 (예: 08:00). 자정을 넘기는 구간만 지원
 * @param zone  야간 판단 기준 시간대
 */
public record QuietHours(LocalTime start, LocalTime end, ZoneId zone) {

    // 야간이면 아침(end)으로 미룬다. 23시 이후면 다음날 아침, 새벽이면 그날 아침
    public OffsetDateTime postpone(OffsetDateTime sendAt) {
        ZonedDateTime local = sendAt.atZoneSameInstant(zone);
        LocalTime time = local.toLocalTime();
        if (!time.isBefore(start)) {
            return local.plusDays(1).with(end).toOffsetDateTime();
        }
        if (time.isBefore(end)) {
            return local.with(end).toOffsetDateTime();
        }
        return sendAt;
    }
}
