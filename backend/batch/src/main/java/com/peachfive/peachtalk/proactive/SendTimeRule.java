package com.peachfive.peachtalk.proactive;

import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.Optional;
import java.util.Random;

/**
 * 선제발화 보낼 시각 규칙 (설계: backend/docs/proactive-message.md 3절). 거르기는 SQL이 하고, 여기서는 "언제"만 계산한다.
 * Spring에 기대지 않는 순수 클래스라 단위 테스트가 쉽다. 랜덤은 생성자로 받아 테스트에서 고정한다.
 *
 * 기준 시각 = max(마지막 메시지 시각, 가장 최근 계획의 send_at)
 * 보낼 시각 = 기준 시각 + 랜덤(N~M시간) × 무응답 배수
 *   단, 무응답 3회면 계획 없음
 *   단, 보낼 시각 < now 면 보낼 시각 = now
 *   단, 야간이면 아침으로 미룸
 */
public class SendTimeRule {

    private static final int MAX_NO_REPLY = 3;   // 3회 연속 무응답이면 사용자가 먼저 말 걸 때까지 중단

    private final QuietHours quietHours;   // 야간 규칙 (SCHEDULE 규칙과 같이 쓴다)
    private final Random random;

    public SendTimeRule(LocalTime quietStart, LocalTime quietEnd, ZoneId zone, Random random) {
        this.quietHours = new QuietHours(quietStart, quietEnd, zone);
        this.random = random;
    }

    /**
     * @param lastMessageAt 대화방 마지막 메시지 시각
     * @param lastPlanAt    마지막 선제발화 계획의 send_at. 없으면 null
     * @param minHours      N (캐릭터별)
     * @param maxHours      M (캐릭터별)
     * @param noReplyStreak 마지막 사용자 메시지 이후 연속 무응답 횟수
     * @param now           스캔 시각
     * @return 보낼 시각. 3회 무응답이면 empty
     */
    public Optional<OffsetDateTime> decide(OffsetDateTime lastMessageAt, OffsetDateTime lastPlanAt,
                                           int minHours, int maxHours, int noReplyStreak, OffsetDateTime now) {
        if (noReplyStreak >= MAX_NO_REPLY) {
            return Optional.empty();
        }
        OffsetDateTime base = later(lastMessageAt, lastPlanAt);
        long multiplier = 1L << noReplyStreak;               // 2의 거듭제곱: 0회 1배, 1회 2배, 2회 4배
        OffsetDateTime sendAt = base.plusMinutes(randomMinutes(minHours, maxHours) * multiplier);
        if (sendAt.isBefore(now)) {
            sendAt = now;                                    // 첫 배포·서버 다운 뒤 첫 스캔에서만 생긴다
        }
        return Optional.of(quietHours.postpone(sendAt));
    }

    private static OffsetDateTime later(OffsetDateTime a, OffsetDateTime b) {
        if (b == null || a.isAfter(b)) {
            return a;
        }
        return b;
    }

    // N~M 시간 사이를 분 단위로 고른다 (양 끝 포함)
    private long randomMinutes(int minHours, int maxHours) {
        int span = (maxHours - minHours) * 60;
        return minHours * 60L + random.nextInt(span + 1);
    }
}
