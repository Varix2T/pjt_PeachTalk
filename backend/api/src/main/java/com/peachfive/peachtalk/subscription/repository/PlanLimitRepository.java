package com.peachfive.peachtalk.subscription.repository;

import com.peachfive.peachtalk.subscription.entity.PlanLimit;
import com.peachfive.peachtalk.subscription.entity.PlanLimitId;
import java.util.Collection;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;

// 한도 조회는 findById(new PlanLimitId(planCode, limitType))로 한다. 없으면 기능 미제공
public interface PlanLimitRepository extends JpaRepository<PlanLimit, PlanLimitId> {

    // 여러 플랜의 한도를 한 번에. 플랜 목록(SUB-1)이 플랜마다 따로 조회하지 않도록
    List<PlanLimit> findAllByIdPlanCodeIn(Collection<String> planCodes);
}
