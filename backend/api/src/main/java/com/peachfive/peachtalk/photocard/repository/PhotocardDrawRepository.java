package com.peachfive.peachtalk.photocard.repository;

import com.peachfive.peachtalk.photocard.service.PhotocardDrawRule.GradePool;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

// 포토카드 뽑기에 쓰는 SQL (S15P31C109-379)
// 횟수 올리기(INSERT ... ON CONFLICT)와 등급별 묶음 조회라 엔티티(JPA) 대신 SQL을 직접 쓴다
@Repository
public class PhotocardDrawRepository {

    private final NamedParameterJdbcTemplate jdbc;

    public PhotocardDrawRepository(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    // 대화 횟수를 1 올리고 올린 뒤의 값을 돌려준다. 첫 대화면 행을 만든다
    // 한 문장으로 처리해서 동시에 두 번 불려도 값이 꼬이지 않는다
    public int increaseMessageCount(Long memberId, Long characterId) {
        Integer count = jdbc.queryForObject("""
                INSERT INTO photocard_progress (member_id, character_id, message_count)
                VALUES (:memberId, :characterId, 1)
                ON CONFLICT (member_id, character_id)
                DO UPDATE SET message_count = photocard_progress.message_count + 1
                RETURNING message_count
                """, Map.of("memberId", memberId, "characterId", characterId), Integer.class);
        return count == null ? 0 : count;
    }

    // 캐릭터의 등급별 확률과, 그 등급에서 회원이 아직 없는 카드 목록
    // 확률을 정한 등급만 나온다 (확률이 없는 캐릭터는 빈 목록)
    public List<GradePool> findGradePools(Long memberId, Long characterId) {
        Map<String, GradePool> pools = new LinkedHashMap<>();
        jdbc.query("""
                SELECT g.code, g.rank, r.rate_percent, p.id AS photocard_id
                FROM photocard_grade_rates r
                JOIN photocard_grades g ON g.code = r.grade_code
                LEFT JOIN photocards p
                       ON p.character_id = r.character_id
                      AND p.grade_code = r.grade_code
                      AND NOT EXISTS (SELECT 1 FROM member_photocards mp
                                      WHERE mp.photocard_id = p.id AND mp.member_id = :memberId)
                WHERE r.character_id = :characterId
                ORDER BY g.rank, p.id
                """, Map.of("memberId", memberId, "characterId", characterId), rs -> {
            String code = rs.getString("code");
            int rank = rs.getInt("rank");
            BigDecimal rate = rs.getBigDecimal("rate_percent");
            GradePool pool = pools.computeIfAbsent(code, key -> new GradePool(key, rank, rate, new ArrayList<>()));
            long photocardId = rs.getLong("photocard_id");
            if (!rs.wasNull()) {
                pool.unownedCardIds().add(photocardId);
            }
        });
        return List.copyOf(pools.values());
    }

    // 회원에게 카드를 준다. 이미 가진 카드면 아무 일도 하지 않고 false (DB 고유 제약)
    public boolean grant(Long memberId, Long photocardId) {
        int inserted = jdbc.update("""
                INSERT INTO member_photocards (member_id, photocard_id)
                VALUES (:memberId, :photocardId)
                ON CONFLICT (member_id, photocard_id) DO NOTHING
                """, Map.of("memberId", memberId, "photocardId", photocardId));
        return inserted == 1;
    }
}
