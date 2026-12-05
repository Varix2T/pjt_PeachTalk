package com.peachfive.peachtalk.proactive;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * 실제 DB를 쓰는 선제발화 테스트의 준비 데이터 (회원·대화방·메시지·계획). 테스트가 @Transactional이라 끝나면 되돌려진다.
 * 캐릭터는 코드에 두지 않고 시드로 들어 있는 것을 ID 순서로 꺼내 쓴다.
 */
class ProactiveTestData {

    private final JdbcTemplate jdbcTemplate;

    ProactiveTestData(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    /** 수신 켠 활성 회원 */
    long member() {
        String unique = UUID.randomUUID().toString().substring(0, 10);
        return jdbcTemplate.queryForObject("""
                INSERT INTO members (email, password_hash, nickname, birthday, status, proactive_enabled)
                VALUES (?, 'x', ?, DATE '2000-01-01', 'ACTIVE', TRUE) RETURNING id
                """, Long.class, unique + "@test.local", unique);
    }

    /** 회원의 대화방. characterIndex는 시드 캐릭터의 순번(0, 1, …). 회원 × 캐릭터마다 대화방은 하나다 */
    long conversation(long memberId, int characterIndex) {
        List<Long> characterIds = jdbcTemplate.queryForList("SELECT id FROM characters ORDER BY id", Long.class);
        return jdbcTemplate.queryForObject(
                "INSERT INTO conversations (member_id, character_id) VALUES (?, ?) RETURNING id",
                Long.class, memberId, characterIds.get(characterIndex));
    }

    long message(long conversationId, String role, OffsetDateTime createdAt) {
        return jdbcTemplate.queryForObject("""
                INSERT INTO messages (conversation_id, role, text, created_at) VALUES (?, ?, '테스트', ?) RETURNING id
                """, Long.class, conversationId, role, createdAt);
    }

    /** IDLE 계획. SENT면 보낸 메시지가 있어야 해서(DB 제약) ASSISTANT 메시지도 같이 넣는다 */
    void idlePlan(long conversationId, OffsetDateTime sendAt, String status) {
        Long sentMessageId = "SENT".equals(status) ? message(conversationId, "ASSISTANT", sendAt) : null;
        jdbcTemplate.update("""
                INSERT INTO proactive_plans (conversation_id, send_at, status, trigger_type, sent_message_id)
                VALUES (?, ?, ?, 'IDLE', ?)
                """, conversationId, sendAt, status, sentMessageId);
    }

    /** 일정 기반 PLANNED 계획. 일정 ID·버전은 로컬 DB에 있는 실제 값과 겹치지 않게 음수로 넣는다 */
    void schedulePlan(long conversationId, OffsetDateTime sendAt) {
        jdbcTemplate.update("""
                INSERT INTO proactive_plans (conversation_id, send_at, status, trigger_type, schedule_id, schedule_version)
                VALUES (?, ?, 'PLANNED', 'SCHEDULE', ?, ?)
                """, conversationId, sendAt, -conversationId, -conversationId);
    }
}
