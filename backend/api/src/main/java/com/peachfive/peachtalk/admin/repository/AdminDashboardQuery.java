package com.peachfive.peachtalk.admin.repository;

import com.peachfive.peachtalk.admin.dto.AdminDashboardResponse.CharacterUsage;
import com.peachfive.peachtalk.admin.dto.AdminDashboardResponse.Chat;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

// 관리자 대시보드 집계 SQL (S15P31C109-343). 조회만 한다
// 여러 테이블을 세고 더하는 일이라 엔티티(JPA) 대신 SQL을 직접 쓴다. 한 메서드 = 한 번의 조회
// FILTER (WHERE ...): 같은 테이블을 한 번만 읽으면서 조건별로 따로 세는 PostgreSQL 문법
// 시각 경계(오늘 0시 등)는 부르는 쪽(AdminDashboardService)이 한국 시간 기준으로 계산해 넘긴다
@Repository
public class AdminDashboardQuery {

    private final NamedParameterJdbcTemplate jdbc;

    public AdminDashboardQuery(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public record MemberCounts(long active, long suspended, long withdrawn, long joinedToday) {
    }

    public record PlanInfo(String code, String name) {
    }

    public record ProactiveCounts(long sent, long replied, long skipped, long canceled) {
    }

    public MemberCounts countMembers(OffsetDateTime todayStart) {
        return jdbc.queryForObject("""
                SELECT count(*) FILTER (WHERE status = 'ACTIVE')         AS active,
                       count(*) FILTER (WHERE status = 'SUSPENDED')      AS suspended,
                       count(*) FILTER (WHERE status = 'WITHDRAWN')      AS withdrawn,
                       count(*) FILTER (WHERE created_at >= :todayStart) AS joined_today
                FROM members
                """, Map.of("todayStart", todayStart),
                (rs, rowNum) -> new MemberCounts(rs.getLong("active"), rs.getLong("suspended"),
                        rs.getLong("withdrawn"), rs.getLong("joined_today")));
    }

    // 플랜 목록 (가격 낮은 순). 플랜 이름을 코드에 적어 두지 않고 테이블에서 읽는다
    public List<PlanInfo> findPlans() {
        return jdbc.query("SELECT code, name FROM plans ORDER BY monthly_price, code",
                (rs, rowNum) -> new PlanInfo(rs.getString("code"), rs.getString("name")));
    }

    // 유료 플랜별 살아 있는 계약 수 (자동 갱신 중 + 해지 예약). 관리자 구독 목록의 "이용 중"과 같은 기준
    public Map<String, Long> countLiveContractsByPlan() {
        Map<String, Long> counts = new LinkedHashMap<>();
        jdbc.query("SELECT plan_code, count(*) AS contracts FROM auto_renewals WHERE status <> 'ENDED' GROUP BY plan_code",
                rs -> {
                    counts.put(rs.getString("plan_code"), rs.getLong("contracts"));
                });
        return counts;
    }

    // 승인된 결제 금액 합계. from 이상 to 미만에 승인된 것만
    public long sumApprovedPayments(OffsetDateTime from, OffsetDateTime to) {
        Long sum = jdbc.queryForObject("""
                SELECT coalesce(sum(amount), 0)
                FROM payments
                WHERE status = 'APPROVED' AND approved_at >= :from AND approved_at < :to
                """, Map.of("from", from, "to", to), Long.class);
        return sum == null ? 0 : sum;
    }

    // 완료된 환불 금액 합계 (즉시 해지 환불, S15P31C109-387). from 이상 to 미만에 완료된 것만
    // 처리 중(REQUESTED)·실패(FAILED)는 돈이 나가지 않았으므로 빼지 않는다
    // V21의 부분 인덱스 ix_payment_refunds_completed(completed_at) WHERE status = 'DONE'을 탄다
    public long sumCompletedRefunds(OffsetDateTime from, OffsetDateTime to) {
        Long sum = jdbc.queryForObject("""
                SELECT coalesce(sum(amount), 0)
                FROM payment_refunds
                WHERE status = 'DONE' AND completed_at >= :from AND completed_at < :to
                """, Map.of("from", from, "to", to), Long.class);
        return sum == null ? 0 : sum;
    }

    public Chat countChat(OffsetDateTime todayStart) {
        return jdbc.queryForObject("""
                SELECT count(*) FILTER (WHERE m.role = 'USER')                    AS user_messages,
                       count(*) FILTER (WHERE m.role = 'ASSISTANT')               AS assistant_messages,
                       count(*) FILTER (WHERE m.status = 'BLOCKED')               AS blocked_messages,
                       count(DISTINCT c.member_id) FILTER (WHERE m.role = 'USER') AS active_members
                FROM messages m
                JOIN conversations c ON c.id = m.conversation_id
                WHERE m.created_at >= :todayStart
                """, Map.of("todayStart", todayStart),
                (rs, rowNum) -> new Chat(rs.getLong("user_messages"), rs.getLong("assistant_messages"),
                        rs.getLong("blocked_messages"), rs.getLong("active_members")));
    }

    // 캐릭터마다 대화방 수와 since 이후 메시지 수. 대화가 없는 캐릭터도 0으로 나온다
    // 숨긴 캐릭터(404)도 빼지 않고 숨김 여부를 함께 준다
    public List<CharacterUsage> countCharacterUsage(OffsetDateTime since) {
        return jdbc.query("""
                SELECT ch.id, ch.name, ch.hidden_at IS NOT NULL AS hidden,
                       (SELECT count(*) FROM conversations c WHERE c.character_id = ch.id) AS conversations,
                       (SELECT count(*)
                        FROM messages m
                        JOIN conversations c ON c.id = m.conversation_id
                        WHERE c.character_id = ch.id AND m.created_at >= :since)          AS recent_messages
                FROM characters ch
                ORDER BY ch.id
                """, Map.of("since", since),
                (rs, rowNum) -> new CharacterUsage(rs.getLong("id"), rs.getString("name"), rs.getBoolean("hidden"),
                        rs.getLong("conversations"), rs.getLong("recent_messages")));
    }

    // since 이후에 보낼 차례였던 선제발화 계획의 결과. 아직 차례가 안 온 계획(PLANNED)은 세지 않는다
    public ProactiveCounts countProactive(OffsetDateTime since) {
        return jdbc.queryForObject("""
                SELECT count(*) FILTER (WHERE status = 'SENT')             AS sent,
                       count(*) FILTER (WHERE status = 'SENT' AND replied) AS replied,
                       count(*) FILTER (WHERE status = 'SKIPPED')          AS skipped,
                       count(*) FILTER (WHERE status = 'CANCELED')         AS canceled
                FROM proactive_plans
                WHERE send_at >= :since
                """, Map.of("since", since),
                (rs, rowNum) -> new ProactiveCounts(rs.getLong("sent"), rs.getLong("replied"),
                        rs.getLong("skipped"), rs.getLong("canceled")));
    }

    // 그 날짜(한국 시간)의 음성 듣기 횟수 합계
    public long sumTtsUsage(LocalDate date) {
        Long sum = jdbc.queryForObject("""
                SELECT coalesce(sum(used_count), 0)
                FROM daily_usages
                WHERE usage_date = :date AND usage_type = 'TTS'
                """, Map.of("date", date), Long.class);
        return sum == null ? 0 : sum;
    }
}
