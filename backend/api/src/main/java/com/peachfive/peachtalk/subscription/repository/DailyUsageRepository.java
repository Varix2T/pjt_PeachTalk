package com.peachfive.peachtalk.subscription.repository;

import com.peachfive.peachtalk.subscription.entity.DailyUsage;
import com.peachfive.peachtalk.subscription.entity.DailyUsageId;
import java.time.LocalDate;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

// 오늘 사용량 조회는 findById(new DailyUsageId(memberId, 오늘(KST), usageType))로 한다
public interface DailyUsageRepository extends JpaRepository<DailyUsage, DailyUsageId> {

    // 사용 횟수만 DB에서 바로 읽는다 (S15P31C109-222)
    // findById는 같은 트랜잭션에서 이미 읽은 엔티티를 돌려줘서, 아래 네이티브 +1·−1 뒤에 옛 값이 나올 수 있다
    @Query("SELECT d.usedCount FROM DailyUsage d WHERE d.id = :id")
    Optional<Integer> findUsedCount(@Param("id") DailyUsageId id);

    // 한도 안이면 사용량 +1 하고 올린 뒤의 횟수를 돌려준다. 한도에 닿아 있으면 아무것도 바꾸지 않고 빈 값 (S15P31C109-222)
    // - 그날 첫 사용이면 1로 새 행을 넣는다
    // - 이미 행이 있으면 used_count < 한도일 때만 +1 (조건이 거짓이면 RETURNING 행이 없다)
    // 한 문장이라 동시 요청에도 한도를 넘지 않는다: 같은 행을 고치는 요청은 앞 요청이 끝날 때까지 기다렸다가
    // 최신 값으로 WHERE를 다시 확인한다 (PostgreSQL ON CONFLICT DO UPDATE의 행 잠금)
    // 주의: 한도가 0이면 첫 INSERT가 조건 없이 1로 들어가므로, 호출하는 쪽이 한도 0을 먼저 막아야 한다
    @Query(value = """
            INSERT INTO daily_usages (member_id, usage_date, usage_type, used_count)
            VALUES (:memberId, :usageDate, :usageType, 1)
            ON CONFLICT (member_id, usage_date, usage_type)
            DO UPDATE SET used_count = daily_usages.used_count + 1
                WHERE daily_usages.used_count < :limit
            RETURNING used_count
            """, nativeQuery = true)
    Optional<Integer> increaseIfBelowLimit(@Param("memberId") Long memberId,
                                           @Param("usageDate") LocalDate usageDate,
                                           @Param("usageType") String usageType,
                                           @Param("limit") int limit);

    // 사용량 −1 (환불). 0 아래로는 내려가지 않는다 (DB 제약 ck_daily_usages_count도 있다)
    // 날짜는 차감한 날짜를 받는다 → 자정을 넘겨 환불돼도 차감한 날짜에서 빠진다
    // flushAutomatically: 같은 트랜잭션에서 바꾼 엔티티(차감 기록 상태)를 먼저 DB에 반영한 뒤 실행한다
    @Modifying(flushAutomatically = true)
    @Query(value = """
            UPDATE daily_usages
            SET used_count = GREATEST(used_count - 1, 0)
            WHERE member_id = :memberId AND usage_date = :usageDate AND usage_type = :usageType
            """, nativeQuery = true)
    int decrease(@Param("memberId") Long memberId,
                 @Param("usageDate") LocalDate usageDate,
                 @Param("usageType") String usageType);
}
