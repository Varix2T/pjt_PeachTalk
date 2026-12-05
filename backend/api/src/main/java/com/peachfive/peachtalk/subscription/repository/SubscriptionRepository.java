package com.peachfive.peachtalk.subscription.repository;

import com.peachfive.peachtalk.subscription.entity.Subscription;
import java.time.OffsetDateTime;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;

public interface SubscriptionRepository extends JpaRepository<Subscription, Long> {

    // 현재 유효한 유료 구독 중 가장 늦게 끝나는 것. 없으면 FREE로 본다
    // 호출 예: findFirstByMemberIdAndPlanCodeNotAndExpiresAtAfterOrderByExpiresAtDesc(id, Subscription.FREE_PLAN_CODE, now)
    Optional<Subscription> findFirstByMemberIdAndPlanCodeNotAndExpiresAtAfterOrderByExpiresAtDesc(
            Long memberId, String planCode, OffsetDateTime now);

    // 가장 늦게 끝나는 유료 이용 기간 (끝났어도 포함). 갱신 대기 중 "방금 끝난 기간"을 보여 줄 때 쓴다 (S15P31C109-299)
    // 호출 예: findFirstByMemberIdAndPlanCodeNotOrderByExpiresAtDesc(id, Subscription.FREE_PLAN_CODE)
    Optional<Subscription> findFirstByMemberIdAndPlanCodeNotOrderByExpiresAtDesc(Long memberId, String planCode);
}
