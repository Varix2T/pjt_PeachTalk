package com.peachfive.peachtalk.subscription.service;

import com.peachfive.peachtalk.subscription.dto.PlanListResponse;
import com.peachfive.peachtalk.subscription.dto.PlanResponse;
import com.peachfive.peachtalk.subscription.entity.LimitType;
import com.peachfive.peachtalk.subscription.entity.Plan;
import com.peachfive.peachtalk.subscription.entity.PlanLimit;
import com.peachfive.peachtalk.subscription.repository.PlanLimitRepository;
import com.peachfive.peachtalk.subscription.repository.PlanRepository;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

// 플랜 목록 (SUB-1, S15P31C109-221). 가격·한도는 코드에 두지 않고 DB(plans, plan_limits)에서 읽는다
@Service
@Transactional(readOnly = true)
public class PlanService {

    private final PlanRepository planRepository;
    private final PlanLimitRepository planLimitRepository;

    public PlanService(PlanRepository planRepository, PlanLimitRepository planLimitRepository) {
        this.planRepository = planRepository;
        this.planLimitRepository = planLimitRepository;
    }

    // 판매 중인 플랜을 가격 오름차순으로. 한도는 한 번에 읽어 플랜별로 묶는다
    public PlanListResponse getPlans() {
        List<Plan> plans = planRepository.findAllByActiveTrueOrderByMonthlyPriceAsc();
        Map<String, List<PlanLimit>> limitsByPlan = planLimitRepository
                .findAllByIdPlanCodeIn(plans.stream().map(Plan::getCode).toList())
                .stream()
                .collect(Collectors.groupingBy(PlanLimit::getPlanCode));

        List<PlanResponse> items = plans.stream()
                .map(plan -> new PlanResponse(plan.getCode(), plan.getName(), plan.getMonthlyPrice(),
                        toLimitMap(limitsByPlan.getOrDefault(plan.getCode(), List.of()))))
                .toList();
        return new PlanListResponse(items);
    }

    // 한도 종류 순서(LimitType 선언 순)대로 담아 응답의 키 순서가 매번 같게 한다
    private static Map<String, Integer> toLimitMap(List<PlanLimit> limits) {
        Map<String, Integer> result = new LinkedHashMap<>();
        limits.stream()
                .sorted(Comparator.comparing(PlanLimit::getLimitType))
                .forEach(limit -> result.put(toKey(limit.getLimitType()), limit.getLimitValue()));
        return result;
    }

    // CHAT_DAILY → chatDaily (앱 응답 키는 camelCase)
    static String toKey(LimitType type) {
        String[] words = type.name().toLowerCase(Locale.ROOT).split("_");
        StringBuilder key = new StringBuilder(words[0]);
        for (int i = 1; i < words.length; i++) {
            key.append(Character.toUpperCase(words[i].charAt(0))).append(words[i].substring(1));
        }
        return key.toString();
    }
}
