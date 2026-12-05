package com.peachfive.peachtalk.admin.repository;

import com.peachfive.peachtalk.admin.dto.AdminCharacterEventResponse.Delivery;
import java.util.Collection;
import java.util.HashMap;
import java.util.Map;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

// 관리자 캐릭터 이벤트 메시지의 발송 결과 집계 SQL (S15P31C109-418). 조회만 한다
// 발송 기록(character_event_deliveries)을 만들고 바꾸는 것은 배치 서버다
@Repository
public class AdminCharacterEventQuery {

    private final NamedParameterJdbcTemplate jdbc;

    public AdminCharacterEventQuery(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    // 이벤트별 상태별 수. 발송 기록이 없는 이벤트(아직 펼치기 전)는 결과에 없다
    public Map<Long, Delivery> countDeliveries(Collection<Long> eventIds) {
        Map<Long, Delivery> result = new HashMap<>();
        if (eventIds.isEmpty()) {
            return result;
        }
        jdbc.query("""
                SELECT event_id,
                       count(*)                                 AS total,
                       count(*) FILTER (WHERE status = 'SENT')    AS sent,
                       count(*) FILTER (WHERE status = 'PENDING') AS pending,
                       count(*) FILTER (WHERE status = 'FAILED')  AS failed
                FROM character_event_deliveries
                WHERE event_id IN (:eventIds)
                GROUP BY event_id
                """, Map.of("eventIds", eventIds),
                rs -> {
                    result.put(rs.getLong("event_id"), new Delivery(rs.getLong("total"), rs.getLong("sent"),
                            rs.getLong("pending"), rs.getLong("failed")));
                });
        return result;
    }
}
