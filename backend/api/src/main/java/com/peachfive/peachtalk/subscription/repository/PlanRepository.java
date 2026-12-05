package com.peachfive.peachtalk.subscription.repository;

import com.peachfive.peachtalk.subscription.entity.Plan;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;

public interface PlanRepository extends JpaRepository<Plan, String> {

    // 구독 화면용: 사용 중인 플랜을 가격 오름차순으로
    List<Plan> findAllByActiveTrueOrderByMonthlyPriceAsc();

    // 결제 주문용: 판매 중인 플랜 하나. 없거나 판매 중지면 비어 있다
    Optional<Plan> findByCodeAndActiveTrue(String code);
}
