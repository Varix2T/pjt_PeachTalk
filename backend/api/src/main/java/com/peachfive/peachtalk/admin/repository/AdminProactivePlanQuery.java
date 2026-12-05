package com.peachfive.peachtalk.admin.repository;

import com.peachfive.peachtalk.admin.dto.AdminEmailMask;
import com.peachfive.peachtalk.admin.dto.AdminProactivePlanResponse;
import com.peachfive.peachtalk.proactive.entity.ProactivePlanStatus;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

// 관리자 선제발화 계획 조회 SQL (S15P31C109-362). 조회만 한다
// 계획 한 줄에 회원·캐릭터·보낸 메시지를 붙여 보여 줘야 해서(테이블 5개) 엔티티(JPA) 대신 SQL을 직접 쓴다
// 계획을 만들고 상태를 바꾸는 것은 배치 서버다 (common의 ProactivePlanRepository). 여기서는 고치지 않는다
@Repository
public class AdminProactivePlanQuery {

    private static final int PREVIEW_LENGTH = 100;

    // 예정(PLANNED)은 곧 나갈 것이 먼저, 나머지(지난 기록)는 최근 것이 먼저
    private static final String UPCOMING_FIRST = "p.send_at ASC, p.id ASC";
    private static final String NEWEST_FIRST = "p.send_at DESC, p.id DESC";

    private final NamedParameterJdbcTemplate jdbc;

    public AdminProactivePlanQuery(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public long count(ProactivePlanStatus status) {
        Long count = jdbc.queryForObject("SELECT count(*) FROM proactive_plans WHERE status = :status",
                Map.of("status", status.name()), Long.class);
        return count == null ? 0 : count;
    }

    // LEFT JOIN messages: 보낸 메시지는 SENT 계획에만 있다
    public List<AdminProactivePlanResponse> find(ProactivePlanStatus status, int page, int size) {
        String order = status == ProactivePlanStatus.PLANNED ? UPCOMING_FIRST : NEWEST_FIRST;
        return jdbc.query("""
                SELECT p.id, p.conversation_id, p.trigger_type, p.status, p.send_at, p.replied, p.created_at,
                       p.sent_message_id,
                       m.id AS member_id, m.email, m.nickname,
                       ch.id AS character_id, ch.name AS character_name,
                       msg.created_at AS sent_at, left(msg.text, :previewLength) AS message_preview
                FROM proactive_plans p
                JOIN conversations c ON c.id = p.conversation_id
                JOIN members m       ON m.id = c.member_id
                JOIN characters ch   ON ch.id = c.character_id
                LEFT JOIN messages msg ON msg.id = p.sent_message_id
                WHERE p.status = :status
                ORDER BY %s
                LIMIT :size OFFSET :offset
                """.formatted(order),
                Map.of("status", status.name(), "previewLength", PREVIEW_LENGTH,
                        "size", size, "offset", (long) page * size),
                (rs, rowNum) -> new AdminProactivePlanResponse(
                        rs.getLong("id"),
                        rs.getLong("conversation_id"),
                        rs.getLong("member_id"),
                        AdminEmailMask.mask(rs.getString("email")),
                        rs.getString("nickname"),
                        rs.getLong("character_id"),
                        rs.getString("character_name"),
                        rs.getString("trigger_type"),
                        rs.getString("status"),
                        rs.getObject("send_at", OffsetDateTime.class),
                        rs.getObject("sent_at", OffsetDateTime.class),
                        rs.getObject("sent_message_id", Long.class),
                        rs.getString("message_preview"),
                        rs.getBoolean("replied"),
                        rs.getObject("created_at", OffsetDateTime.class)));
    }
}
