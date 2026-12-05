package com.peachfive.peachtalk.proactive.repository;

import com.peachfive.peachtalk.proactive.entity.ProactivePlan;
import com.peachfive.peachtalk.proactive.entity.ProactivePlanStatus;
import java.time.OffsetDateTime;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

/** 스캔 잡은 saveAll로 저장하고, 발송 잡이 아래 둘로 집어 간다. 관리자 API 조회는 필요할 때 추가 */
public interface ProactivePlanRepository extends JpaRepository<ProactivePlan, Long> {

    // 발송 폴링(1분): 시각이 지난 PLANNED 계획이 있을 때만 발송 잡을 띄운다 (빈 실행 기록을 남기지 않기 위해)
    boolean existsByStatusAndSendAtLessThanEqual(ProactivePlanStatus status, OffsetDateTime now);

    // 발송 잡: 시각이 지난 PLANNED 계획을 오래된 것부터 하나씩 집는다. 처리하면 상태가 바뀌어 다음 호출에선 안 나온다.
    // 서버 1대 전제. 2대가 되면 둘이 같은 계획을 집을 수 있으므로 FOR UPDATE SKIP LOCKED나 상태 선점 UPDATE 추가
    Optional<ProactivePlan> findFirstByStatusAndSendAtLessThanEqualOrderBySendAtAsc(
            ProactivePlanStatus status, OffsetDateTime now);

    // 일정 스캔(321): 같은 대화에 잡혀 있는 PLANNED 계획. 부분 고유 인덱스 덕에 많아야 하나다
    Optional<ProactivePlan> findByConversationIdAndStatus(Long conversationId, ProactivePlanStatus status);

    // 일정 스캔(321): 이 일정·버전으로 만든 계획 전부. PLANNED·SENT가 있으면 다시 만들지 않고, 나머지 수로 재시도 횟수를 센다
    List<ProactivePlan> findByScheduleIdAndScheduleVersion(Long scheduleId, Long scheduleVersion);

    // 회원당 하루 1건(321): 이 회원의 모든 대화방에서 send_at이 [from, to) 안인 계획. 대화방이 달라도(다른 캐릭터) 같이 센다
    @Query("""
            SELECT p FROM ProactivePlan p
            WHERE p.status IN :statuses AND p.sendAt >= :from AND p.sendAt < :to
              AND p.conversationId IN (SELECT c.id FROM Conversation c WHERE c.memberId = :memberId)
            ORDER BY p.id
            """)
    List<ProactivePlan> findMemberPlans(@Param("memberId") Long memberId,
                                        @Param("statuses") Collection<ProactivePlanStatus> statuses,
                                        @Param("from") OffsetDateTime from, @Param("to") OffsetDateTime to);
}
