package com.peachfive.peachtalk.photocard.repository;

import java.time.OffsetDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

// 사진첩 조회 SQL (S15P31C109-380). 조회만 한다
// 얻은 카드 한 줄에 카드·등급 이름을 붙여야 해서(테이블 3개) 엔티티(JPA) 대신 SQL을 직접 쓴다
@Repository
public class PhotocardAlbumRepository {

    // 회원이 얻은 포토카드 한 장. imageKey는 S3 키라 응답에 넣기 전에 주소로 바꾼다
    public record OwnedPhotocard(Long photocardId, Long characterId, String gradeCode, String gradeName,
                                 String imageKey, OffsetDateTime acquiredAt) {
    }

    private static final String SELECT_OWNED = """
            SELECT p.id, p.character_id, g.code AS grade_code, g.name AS grade_name, p.image_key, mp.acquired_at
            FROM member_photocards mp
            JOIN photocards p ON p.id = mp.photocard_id
            JOIN photocard_grades g ON g.code = p.grade_code
            WHERE mp.member_id = :memberId
            """;

    private static final RowMapper<OwnedPhotocard> MAPPER = (rs, rowNum) -> new OwnedPhotocard(
            rs.getLong("id"),
            rs.getLong("character_id"),
            rs.getString("grade_code"),
            rs.getString("grade_name"),
            rs.getString("image_key"),
            rs.getObject("acquired_at", OffsetDateTime.class));

    private final NamedParameterJdbcTemplate jdbc;

    public PhotocardAlbumRepository(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    // 최근에 얻은 카드가 먼저. characterId가 null이면 모든 캐릭터
    public List<OwnedPhotocard> findOwned(Long memberId, Long characterId) {
        Map<String, Object> params = new HashMap<>();
        params.put("memberId", memberId);
        String filter = "";
        if (characterId != null) {
            params.put("characterId", characterId);
            filter = " AND p.character_id = :characterId";
        }
        return jdbc.query(SELECT_OWNED + filter + " ORDER BY mp.acquired_at DESC, mp.id DESC", params, MAPPER);
    }

    public Optional<OwnedPhotocard> findOwnedOne(Long memberId, Long photocardId) {
        return jdbc.query(SELECT_OWNED + " AND p.id = :photocardId",
                Map.of("memberId", memberId, "photocardId", photocardId), MAPPER).stream().findFirst();
    }

    // 이 이미지 키의 카드를 회원이 얻었는지 (이미지 조회 권한)
    public boolean ownsImage(Long memberId, String imageKey) {
        Boolean owns = jdbc.queryForObject("""
                SELECT EXISTS (SELECT 1 FROM member_photocards mp
                               JOIN photocards p ON p.id = mp.photocard_id
                               WHERE mp.member_id = :memberId AND p.image_key = :imageKey)
                """, Map.of("memberId", memberId, "imageKey", imageKey), Boolean.class);
        return Boolean.TRUE.equals(owns);
    }

    // 이 이미지 키로 등록된 카드가 있는지 (관리자의 이미지 조회 권한)
    public boolean existsImage(String imageKey) {
        Boolean exists = jdbc.queryForObject("SELECT EXISTS (SELECT 1 FROM photocards WHERE image_key = :imageKey)",
                Map.of("imageKey", imageKey), Boolean.class);
        return Boolean.TRUE.equals(exists);
    }
}
