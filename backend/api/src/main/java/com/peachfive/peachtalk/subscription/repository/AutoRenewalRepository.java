package com.peachfive.peachtalk.subscription.repository;

import com.peachfive.peachtalk.subscription.entity.AutoRenewal;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

// "살아 있는 계약" = ENDED가 아닌 계약 (ACTIVE, CANCEL_SCHEDULED)
// 조건에 ENDED를 값으로 직접 적어서 V6의 부분 인덱스(WHERE status <> 'ENDED')를 쓸 수 있게 한다
public interface AutoRenewalRepository extends JpaRepository<AutoRenewal, Long> {

    // 회원의 살아 있는 계약 (회원당 최대 하나, DB 부분 UNIQUE). 내 구독 조회·구독 시작·해지·탈퇴에서 쓴다
    @Query("""
            SELECT a FROM AutoRenewal a
            WHERE a.memberId = :memberId
              AND a.status <> com.peachfive.peachtalk.subscription.entity.AutoRenewalStatus.ENDED
            """)
    Optional<AutoRenewal> findLiveByMemberId(@Param("memberId") Long memberId);

    // 기간이 끝난(now 이전) 살아 있는 계약 ID. 기간 끝이 이른 순
    // 자동 갱신 스케줄러가 ID만 받아서 한 건씩 각자의 트랜잭션으로 처리한다
    @Query("""
            SELECT a.id FROM AutoRenewal a
            WHERE a.status <> com.peachfive.peachtalk.subscription.entity.AutoRenewalStatus.ENDED
              AND a.currentPeriodEnd <= :now
            ORDER BY a.currentPeriodEnd
            """)
    List<Long> findDueIds(@Param("now") OffsetDateTime now);

    // 이 카드를 쓰는 살아 있는 계약이 있는지. 카드 목록의 사용 중 여부·카드 삭제 전 확인에서 쓴다
    @Query("""
            SELECT COUNT(a) > 0 FROM AutoRenewal a
            WHERE a.billingKeyId = :billingKeyId
              AND a.status <> com.peachfive.peachtalk.subscription.entity.AutoRenewalStatus.ENDED
            """)
    boolean isCardInUse(@Param("billingKeyId") Long billingKeyId);
}
