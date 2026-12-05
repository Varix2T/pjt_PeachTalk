package com.peachfive.peachtalk.event.repository;

import com.peachfive.peachtalk.event.entity.CharacterEventDelivery;
import com.peachfive.peachtalk.event.entity.CharacterEventDeliveryStatus;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

/**
 * 발송 기록. 펼치기는 배치가 INSERT … SELECT 한 번으로 넣고(대상이 많을 수 있어 엔티티로 하나씩 만들지 않는다),
 * 1건씩 보내기에 쓴다. 관리자 발송 결과 집계는 api의 AdminCharacterEventQuery가 SQL로 센다
 */
public interface CharacterEventDeliveryRepository extends JpaRepository<CharacterEventDelivery, Long> {

    // 펼치기: 그 캐릭터와 대화방이 있는 활성 회원을 PENDING으로 한 번에 넣는다. 넣은 수를 돌려준다
    // 선제발화 수신 설정(proactive_enabled)은 보지 않는다(이벤트는 공지). 푸시 수신 설정은 보낼 때 본다
    // ON CONFLICT: 같은 이벤트를 다시 펼쳐도 한 회원에 한 줄뿐이다
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query(value = """
            INSERT INTO character_event_deliveries (event_id, member_id, conversation_id)
            SELECT :eventId, c.member_id, c.id
            FROM conversations c
            JOIN members m ON m.id = c.member_id
            WHERE c.character_id = :characterId AND m.status = 'ACTIVE'
            ON CONFLICT (event_id, member_id) DO NOTHING
            """, nativeQuery = true)
    int insertRecipients(@Param("eventId") Long eventId, @Param("characterId") Long characterId);

    // 1건씩 보내기: 이번 실행에서 아직 보지 않은(id > afterId) PENDING을 오래된 것부터.
    // 잠금을 못 잡아 PENDING으로 남은 건은 이번 실행에서는 건너뛰고 다음 분 실행에서 다시 본다
    Optional<CharacterEventDelivery> findFirstByStatusAndIdGreaterThanOrderByIdAsc(
            CharacterEventDeliveryStatus status, Long afterId);
}
