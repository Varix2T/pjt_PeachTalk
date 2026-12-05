package com.peachfive.peachtalk.event.repository;

import com.peachfive.peachtalk.event.entity.CharacterEvent;
import com.peachfive.peachtalk.event.entity.CharacterEventStatus;
import jakarta.persistence.LockModeType;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

/** 관리자 API(등록·수정·취소)와 배치(발송)가 쓴다 */
public interface CharacterEventRepository extends JpaRepository<CharacterEvent, Long> {

    // 관리자 목록: 캐릭터의 이벤트를 보낼 시각 최신순으로
    List<CharacterEvent> findByCharacterIdOrderBySendAtDescIdDesc(Long characterId);

    // 상태를 바꿀 때 행을 잠근다 (SELECT … FOR UPDATE).
    // 관리자의 수정·취소와 배치의 펼치기(SCHEDULED → SENDING)가 동시에 일어나도 한쪽이 끝난 뒤의 상태를 보게 한다
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT e FROM CharacterEvent e WHERE e.id = :id")
    Optional<CharacterEvent> findForUpdate(@Param("id") Long id);

    // 배치 폴링(매분): 시각이 된 SCHEDULED가 있거나, 보내는 중(SENDING)인 이벤트가 있을 때만 잡을 띄운다
    boolean existsByStatusAndSendAtLessThanEqual(CharacterEventStatus status, OffsetDateTime now);

    boolean existsByStatus(CharacterEventStatus status);

    // 배치: 시각이 된 SCHEDULED를 오래된 것부터 하나씩 펼친다
    Optional<CharacterEvent> findFirstByStatusAndSendAtLessThanEqualOrderBySendAtAscIdAsc(
            CharacterEventStatus status, OffsetDateTime now);

    // 배치: 남은 PENDING이 없는 SENDING 이벤트를 모두 DONE으로 (대상 0명인 이벤트도 여기서 끝난다)
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query(value = """
            UPDATE character_events e SET status = 'DONE', updated_at = now()
            WHERE e.status = 'SENDING'
              AND NOT EXISTS (SELECT 1 FROM character_event_deliveries d
                              WHERE d.event_id = e.id AND d.status = 'PENDING')
            """, nativeQuery = true)
    int finishSendingWithoutPending();
}
