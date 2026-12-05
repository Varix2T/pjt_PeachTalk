package com.peachfive.peachtalk.subscription.service;

import com.peachfive.peachtalk.common.config.ClockConfig;
import com.peachfive.peachtalk.common.exception.BusinessException;
import com.peachfive.peachtalk.common.exception.ErrorCode;
import com.peachfive.peachtalk.subscription.dto.TodayUsageResponse;
import com.peachfive.peachtalk.subscription.entity.DailyUsageId;
import com.peachfive.peachtalk.subscription.entity.LimitType;
import com.peachfive.peachtalk.subscription.entity.PlanLimit;
import com.peachfive.peachtalk.subscription.entity.PlanLimitId;
import com.peachfive.peachtalk.subscription.entity.UsageCharge;
import com.peachfive.peachtalk.subscription.entity.UsageType;
import com.peachfive.peachtalk.subscription.repository.DailyUsageRepository;
import com.peachfive.peachtalk.subscription.repository.PlanLimitRepository;
import com.peachfive.peachtalk.subscription.repository.UsageChargeRepository;
import java.time.Clock;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 하루 사용량 차감·환불 (S15P31C109-222).
 * 날짜는 KST 기준(Clock 빈이 KST). 한도는 지금 플랜(SubscriptionService)의 plan_limits 값이다.
 *
 * 쓰는 순서 (채팅 예):
 *   charge (FastAPI 호출 전) → 정상 답변이면 끝 / 정상 답변을 못 받으면 refund
 *   가드레일 차단(입력·출력)·시간 초과·FastAPI 오류는 모두 refund → 정상 답변만 1회로 센다
 *
 * charge·refund는 각자 짧은 트랜잭션으로 바로 커밋해야 한다.
 * 호출하는 쪽이 FastAPI 호출까지 하나의 트랜잭션으로 묶으면 daily_usages 행 잠금을 그동안 붙잡아
 * 같은 회원의 다른 캐릭터 요청이 모두 기다리게 된다 (ChatService는 메서드 전체에 트랜잭션을 걸지 않는다)
 */
@Service
public class UsageService {

    private final DailyUsageRepository dailyUsageRepository;
    private final UsageChargeRepository usageChargeRepository;
    private final PlanLimitRepository planLimitRepository;
    private final SubscriptionService subscriptionService;
    private final Clock clock;

    public UsageService(DailyUsageRepository dailyUsageRepository,
                        UsageChargeRepository usageChargeRepository,
                        PlanLimitRepository planLimitRepository,
                        SubscriptionService subscriptionService,
                        Clock clock) {
        this.dailyUsageRepository = dailyUsageRepository;
        this.usageChargeRepository = usageChargeRepository;
        this.planLimitRepository = planLimitRepository;
        this.subscriptionService = subscriptionService;
        this.clock = clock;
    }

    /**
     * 사용량 1회 차감. 차감한 뒤 오늘 남은 횟수를 돌려준다.
     * 같은 requestKey로 이미 차감돼 있으면(재시도) 다시 세지 않고 남은 횟수만 돌려준다.
     * 환불됐던 requestKey면 오늘 날짜로 다시 센다.
     * 한도를 넘으면 429 USAGE_LIMIT_EXCEEDED. 이때 차감 기록도 함께 롤백되어 아무것도 남지 않는다.
     */
    @Transactional
    public int charge(Long memberId, UsageType usageType, String requestKey) {
        LocalDate today = LocalDate.now(clock);
        OffsetDateTime now = OffsetDateTime.now(clock);
        int limit = limitOf(memberId, usageType);

        // ① 차감 기록: 처음 온 요청이면 CHARGED로 들어간다
        int inserted = usageChargeRepository.insertIfAbsent(memberId, usageType.name(), requestKey, today, now);
        if (inserted == 0) {
            // 이미 기록이 있음 → 잠그고 상태 확인 (같은 요청의 차감·환불이 겹쳐도 하나씩)
            UsageCharge charge = usageChargeRepository.findForUpdate(memberId, usageType, requestKey)
                    .orElseThrow(() -> new IllegalStateException("차감 기록을 찾을 수 없습니다. key=" + requestKey));
            if (charge.isCharged()) {
                return remaining(limit, usedOn(memberId, today, usageType));
            }
            charge.markRecharged(today, now);
        }

        // ② 사용량 +1. 한도 0(기능 미제공 포함)은 첫 INSERT가 조건 없이 들어가므로 먼저 막는다
        if (limit <= 0) {
            throw new BusinessException(ErrorCode.USAGE_LIMIT_EXCEEDED);
        }
        int used = dailyUsageRepository.increaseIfBelowLimit(memberId, today, usageType.name(), limit)
                .orElseThrow(() -> new BusinessException(ErrorCode.USAGE_LIMIT_EXCEEDED));
        return remaining(limit, used);
    }

    /**
     * 차감 1회 환불. 차감한 날짜의 사용량에서 뺀다.
     * 기록이 없거나(429로 롤백됨) 이미 환불됐으면 아무것도 하지 않는다 → 여러 번 불러도 한 번만 환불된다.
     */
    @Transactional
    public void refund(Long memberId, UsageType usageType, String requestKey) {
        usageChargeRepository.findForUpdate(memberId, usageType, requestKey)
                .filter(charge -> charge.markRefunded(OffsetDateTime.now(clock)))
                .ifPresent(charge -> dailyUsageRepository.decrease(memberId, charge.getUsageDate(), usageType.name()));
    }

    /**
     * 지금 플랜에서 이 기능을 쓸 수 있는지 (한도 행이 있고 0보다 큼).
     * 플랜 이름(PRO·MAX)을 코드에 두지 않고 plan_limits로 판단한다. 음성 듣기 권한 확인에 쓴다 (S15P31C109-315)
     */
    @Transactional(readOnly = true)
    public boolean isAvailable(Long memberId, UsageType usageType) {
        return limitOf(memberId, usageType) > 0;
    }

    /** 오늘 남은 횟수 (차감 없이 조회). 이미 답변이 끝난 재시도 응답 등에 쓴다 */
    @Transactional(readOnly = true)
    public int getRemaining(Long memberId, UsageType usageType) {
        return remaining(limitOf(memberId, usageType), usedOn(memberId, LocalDate.now(clock), usageType));
    }

    /**
     * SUB-3 오늘 사용량 조회.
     * 지금 플랜에 한도 행이 있는 종류만 UsageType 선언 순서(CHAT, TTS, PROACTIVE)대로 담는다.
     * 오늘 아직 쓰지 않았으면 used 0.
     */
    @Transactional(readOnly = true)
    public TodayUsageResponse getTodayUsage(Long memberId) {
        LocalDate today = LocalDate.now(clock);
        String planCode = subscriptionService.getCurrentPlanCode(memberId);
        Map<LimitType, Integer> limits = planLimitRepository.findAllByIdPlanCodeIn(List.of(planCode)).stream()
                .collect(Collectors.toMap(PlanLimit::getLimitType, PlanLimit::getLimitValue));

        List<TodayUsageResponse.Usage> usages = Arrays.stream(UsageType.values())
                .filter(type -> limits.containsKey(type.limitType()))
                .map(type -> {
                    int limit = limits.get(type.limitType());
                    int used = usedOn(memberId, today, type);
                    return new TodayUsageResponse.Usage(type.name(), limit, used, remaining(limit, used));
                })
                .toList();

        // 다음 날 0시 KST. Clock이 KST라 오프셋은 +09:00으로 나간다
        OffsetDateTime resetsAt = today.plusDays(1).atStartOfDay(ClockConfig.KST).toOffsetDateTime();
        return new TodayUsageResponse(planCode, today, resetsAt, usages);
    }

    // 지금 플랜의 한도. plan_limits에 행이 없으면 기능 미제공 → 0
    private int limitOf(Long memberId, UsageType usageType) {
        String planCode = subscriptionService.getCurrentPlanCode(memberId);
        return planLimitRepository.findById(new PlanLimitId(planCode, usageType.limitType()))
                .map(PlanLimit::getLimitValue)
                .orElse(0);
    }

    private int usedOn(Long memberId, LocalDate date, UsageType usageType) {
        return dailyUsageRepository.findUsedCount(new DailyUsageId(memberId, date, usageType)).orElse(0);
    }

    // 플랜이 내려간 날은 사용량이 새 한도보다 클 수 있다 → 0 아래로 내려가지 않게
    private static int remaining(int limit, int used) {
        return Math.max(limit - used, 0);
    }
}
