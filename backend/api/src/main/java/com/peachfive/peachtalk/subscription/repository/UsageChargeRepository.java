package com.peachfive.peachtalk.subscription.repository;

import com.peachfive.peachtalk.subscription.entity.UsageCharge;
import com.peachfive.peachtalk.subscription.entity.UsageType;
import jakarta.persistence.LockModeType;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

// 사용량 차감 기록 (S15P31C109-222)
public interface UsageChargeRepository extends JpaRepository<UsageCharge, Long> {

    // 이 요청의 차감 기록이 없을 때만 CHARGED로 넣는다 (넣었으면 1, 이미 있었으면 0)
    // 같은 메시지 재시도가 동시에 와도 오류 없이 한 행만 생긴다
    // (그냥 INSERT면 두 번째가 UNIQUE 오류 → PostgreSQL은 그 트랜잭션 전체를 못 쓰게 되어 500이 난다)
    // 시각은 서비스의 Clock 값을 받는다 (테스트에서 시각을 고정할 수 있게)
    @Modifying
    @Query(value = """
            INSERT INTO usage_charges (member_id, usage_type, request_key, usage_date, status, created_at, updated_at)
            VALUES (:memberId, :usageType, :requestKey, :usageDate, 'CHARGED', :now, :now)
            ON CONFLICT (member_id, usage_type, request_key) DO NOTHING
            """, nativeQuery = true)
    int insertIfAbsent(@Param("memberId") Long memberId,
                       @Param("usageType") String usageType,
                       @Param("requestKey") String requestKey,
                       @Param("usageDate") LocalDate usageDate,
                       @Param("now") OffsetDateTime now);

    // 이 요청의 차감 기록을 잠그고 읽는다 (SELECT ... FOR UPDATE)
    // 같은 요청의 차감·환불이 겹쳐도 한 번에 하나씩 상태를 확인하고 바꾼다. 잠금은 트랜잭션이 끝날 때 풀린다
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("""
            SELECT c FROM UsageCharge c
            WHERE c.memberId = :memberId AND c.usageType = :usageType AND c.requestKey = :requestKey
            """)
    Optional<UsageCharge> findForUpdate(@Param("memberId") Long memberId,
                                        @Param("usageType") UsageType usageType,
                                        @Param("requestKey") String requestKey);
}
