package com.peachfive.peachtalk.admin.repository;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

// 관리자 포토카드 관리 SQL (S15P31C109-381)
// 포토카드 테이블은 엔티티(JPA) 없이 SQL로 다룬다 (뽑기 PhotocardDrawRepository, 사진첩 PhotocardAlbumRepository와 같은 방식)
@Repository
public class AdminPhotocardRepository {

    // 포토카드 한 장. ownerCount: 이 카드를 얻은 회원 수
    public record PhotocardRow(Long id, Long characterId, String gradeCode, String gradeName, String imageKey,
                               long ownerCount, OffsetDateTime createdAt) {
    }

    // 등급 하나와 그 캐릭터의 확률. ratePercent가 null이면 아직 정하지 않은 것
    public record GradeRateRow(String gradeCode, String gradeName, int rank, BigDecimal ratePercent) {
    }

    private static final String SELECT_CARD = """
            SELECT p.id, p.character_id, p.grade_code, g.name AS grade_name, p.image_key, p.created_at,
                   (SELECT count(*) FROM member_photocards mp WHERE mp.photocard_id = p.id) AS owner_count
            FROM photocards p
            JOIN photocard_grades g ON g.code = p.grade_code
            """;

    private static final RowMapper<PhotocardRow> CARD_MAPPER = (rs, rowNum) -> new PhotocardRow(
            rs.getLong("id"),
            rs.getLong("character_id"),
            rs.getString("grade_code"),
            rs.getString("grade_name"),
            rs.getString("image_key"),
            rs.getLong("owner_count"),
            rs.getObject("created_at", OffsetDateTime.class));

    private final NamedParameterJdbcTemplate jdbc;

    public AdminPhotocardRepository(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    // 높은 등급이 먼저, 같은 등급 안에서는 등록한 순서
    public List<PhotocardRow> findCards(Long characterId) {
        return jdbc.query(SELECT_CARD + " WHERE p.character_id = :characterId ORDER BY g.rank, p.id",
                Map.of("characterId", characterId), CARD_MAPPER);
    }

    public Optional<PhotocardRow> findCard(Long photocardId) {
        return jdbc.query(SELECT_CARD + " WHERE p.id = :photocardId",
                Map.of("photocardId", photocardId), CARD_MAPPER).stream().findFirst();
    }

    public Long insertCard(Long characterId, String gradeCode, String imageKey) {
        return jdbc.queryForObject("""
                INSERT INTO photocards (character_id, grade_code, image_key)
                VALUES (:characterId, :gradeCode, :imageKey)
                RETURNING id
                """, Map.of("characterId", characterId, "gradeCode", gradeCode, "imageKey", imageKey), Long.class);
    }

    public void updateGrade(Long photocardId, String gradeCode) {
        jdbc.update("UPDATE photocards SET grade_code = :gradeCode WHERE id = :photocardId",
                Map.of("photocardId", photocardId, "gradeCode", gradeCode));
    }

    public void deleteCard(Long photocardId) {
        jdbc.update("DELETE FROM photocards WHERE id = :photocardId", Map.of("photocardId", photocardId));
    }

    // 모든 등급의 코드 (높은 등급이 먼저)
    public List<String> findGradeCodes() {
        return jdbc.queryForList("SELECT code FROM photocard_grades ORDER BY rank", Map.of(), String.class);
    }

    // 모든 등급을 높은 순서로 주고, 이 캐릭터가 정한 확률을 붙인다 (정하지 않았으면 null)
    public List<GradeRateRow> findGradeRates(Long characterId) {
        return jdbc.query("""
                SELECT g.code, g.name, g.rank, r.rate_percent
                FROM photocard_grades g
                LEFT JOIN photocard_grade_rates r ON r.grade_code = g.code AND r.character_id = :characterId
                ORDER BY g.rank
                """, Map.of("characterId", characterId), (rs, rowNum) -> new GradeRateRow(
                rs.getString("code"),
                rs.getString("name"),
                rs.getInt("rank"),
                rs.getBigDecimal("rate_percent")));
    }

    // 이 캐릭터의 확률을 통째로 바꾼다 (지우고 다시 넣는다)
    public void replaceGradeRates(Long characterId, Map<String, BigDecimal> rateByGrade) {
        jdbc.update("DELETE FROM photocard_grade_rates WHERE character_id = :characterId",
                Map.of("characterId", characterId));
        rateByGrade.forEach((gradeCode, rate) -> jdbc.update("""
                INSERT INTO photocard_grade_rates (character_id, grade_code, rate_percent)
                VALUES (:characterId, :gradeCode, :rate)
                """, Map.of("characterId", characterId, "gradeCode", gradeCode, "rate", rate)));
    }
}
