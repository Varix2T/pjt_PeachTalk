package com.peachfive.peachtalk.proactive.schedule;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

/**
 * 일정 조회 대상을 고르는 SQL을 실제 DB로 확인한다 (설계 11절). PeachtalkBatchApplicationTests처럼 DB가 실행 중이어야 한다.
 * 테스트가 넣은 행은 @Transactional이라 끝나면 되돌려진다.
 */
@SpringBootTest
@Transactional
class ScheduleScanTargetQueryTest {

    @Autowired
    ScheduleScanTargetQuery query;

    @Autowired
    JdbcTemplate jdbcTemplate;

    @Test
    void 수신_켠_활성_회원의_최근_대화방만_고른다() {
        long recent = conversation(member("ACTIVE", true), 1);
        long recentWithIdlePlan = conversation(member("ACTIVE", true), 1);
        plan(recentWithIdlePlan, "IDLE", "PLANNED");
        long proactiveOff = conversation(member("ACTIVE", false), 1);
        long suspended = conversation(member("SUSPENDED", true), 1);
        long old = conversation(member("ACTIVE", true), 40);
        long alreadyPlanned = conversation(member("ACTIVE", true), 1);
        plan(alreadyPlanned, "SCHEDULE", "PLANNED");
        long sentBefore = conversation(member("ACTIVE", true), 1);
        plan(sentBefore, "SCHEDULE", "SKIPPED");   // 끝난 일정 계획은 다음 일정 조회를 막지 않는다

        List<Long> found = query.findTargets(30).stream().map(ScheduleScanTarget::conversationId).toList();

        assertThat(found).contains(recent, recentWithIdlePlan, sentBefore)
                .doesNotContain(proactiveOff, suspended, old, alreadyPlanned);
    }

    // 관리자가 숨긴 캐릭터의 대화방은 일정도 조회하지 않는다 (S15P31C109-404). 테스트 트랜잭션이라 끝나면 되돌려진다
    @Test
    void 숨긴_캐릭터의_대화방은_고르지_않는다() {
        long conversationId = conversation(member("ACTIVE", true), 1);
        jdbcTemplate.update("UPDATE characters SET hidden_at = now() WHERE id = ?", anyCharacterId());

        List<Long> found = query.findTargets(30).stream().map(ScheduleScanTarget::conversationId).toList();

        assertThat(found).doesNotContain(conversationId);
    }

    @Test
    void 대상에는_회원과_캐릭터_ID가_담긴다() {
        long memberId = member("ACTIVE", true);
        long conversationId = conversation(memberId, 1);

        ScheduleScanTarget target = query.findTargets(30).stream()
                .filter(found -> found.conversationId() == conversationId)
                .findFirst().orElseThrow();

        assertThat(target.memberId()).isEqualTo(memberId);
        assertThat(target.characterId()).isEqualTo(anyCharacterId());
    }

    private long member(String status, boolean proactiveEnabled) {
        String unique = UUID.randomUUID().toString().substring(0, 10);
        return jdbcTemplate.queryForObject("""
                INSERT INTO members (email, password_hash, nickname, birthday, status, proactive_enabled)
                VALUES (?, 'x', ?, DATE '2000-01-01', ?, ?) RETURNING id
                """, Long.class, unique + "@test.local", unique, status, proactiveEnabled);
    }

    // 대화방 하나와, daysAgo일 전에 보낸 사용자 메시지 하나
    private long conversation(long memberId, int daysAgo) {
        long conversationId = jdbcTemplate.queryForObject(
                "INSERT INTO conversations (member_id, character_id) VALUES (?, ?) RETURNING id",
                Long.class, memberId, anyCharacterId());
        jdbcTemplate.update("""
                INSERT INTO messages (conversation_id, role, text, created_at)
                VALUES (?, 'USER', '테스트', now() - make_interval(days => ?))
                """, conversationId, daysAgo);
        return conversationId;
    }

    private void plan(long conversationId, String triggerType, String status) {
        boolean schedule = "SCHEDULE".equals(triggerType);
        jdbcTemplate.update("""
                INSERT INTO proactive_plans (conversation_id, send_at, status, trigger_type, schedule_id, schedule_version)
                VALUES (?, now() + interval '1 hour', ?, ?, ?, ?)
                """, conversationId, status, triggerType,
                schedule ? conversationId : null, schedule ? conversationId : null);
    }

    // 캐릭터는 코드에 두지 않는다. 시드로 들어 있는 아무 캐릭터나 쓴다
    private long anyCharacterId() {
        return jdbcTemplate.queryForObject("SELECT min(id) FROM characters", Long.class);
    }
}
