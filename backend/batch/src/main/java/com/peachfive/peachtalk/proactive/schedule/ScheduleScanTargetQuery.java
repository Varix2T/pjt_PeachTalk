package com.peachfive.peachtalk.proactive.schedule;

import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * 일정을 조회할 대화방을 고른다 (설계 11절). 일정 API는 회원 × 캐릭터마다 한 번씩 불러야 해서, 부를 대상을 DB에서 먼저 줄인다.
 *  - 회원이 ACTIVE이고 선제발화 수신 켬 (IDLE 스캔과 같은 조건)
 *  - 관리자가 숨긴 캐릭터의 대화방은 제외 (IDLE 스캔과 같은 조건, S15P31C109-404)
 *  - 최근 N일 안에 사용자 메시지가 있는 대화방만 (일정은 사용자 메시지에서 나온다. 오래 떠난 사용자는 부르지 않는다)
 *  - 일정 기반 PLANNED 계획이 이미 잡혀 있는 대화방은 제외 (대화방당 PLANNED는 하나라 더 만들 수 없다)
 * "회원당 하루 1건"은 보낼 시각이 정해진 뒤 SchedulePlanService가 확인한다 (보낼 날짜를 여기서는 모른다).
 * IDLE과 달리 "연속 무응답 3회" 제한은 두지 않는다.
 */
@Component
public class ScheduleScanTargetQuery {

    private static final String SQL = """
            SELECT c.id AS conversation_id, c.member_id, c.character_id
            FROM conversations c
            JOIN members mb ON mb.id = c.member_id AND mb.status = 'ACTIVE' AND mb.proactive_enabled
            JOIN characters ch ON ch.id = c.character_id AND ch.hidden_at IS NULL
            WHERE EXISTS (
                      SELECT 1 FROM messages m
                      WHERE m.conversation_id = c.id AND m.role = 'USER'
                        AND m.created_at > now() - make_interval(days => ?)
                  )
              AND NOT EXISTS (
                      SELECT 1 FROM proactive_plans p
                      WHERE p.conversation_id = c.id AND p.status = 'PLANNED' AND p.trigger_type = 'SCHEDULE'
                  )
            ORDER BY c.id
            """;

    private final JdbcTemplate jdbcTemplate;

    public ScheduleScanTargetQuery(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public List<ScheduleScanTarget> findTargets(int recentDays) {
        return jdbcTemplate.query(SQL,
                (rs, rowNum) -> new ScheduleScanTarget(
                        rs.getLong("conversation_id"), rs.getLong("member_id"), rs.getLong("character_id")),
                recentDays);
    }
}
