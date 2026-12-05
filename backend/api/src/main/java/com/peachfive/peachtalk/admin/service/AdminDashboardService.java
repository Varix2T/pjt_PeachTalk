package com.peachfive.peachtalk.admin.service;

import com.peachfive.peachtalk.admin.dto.AdminDashboardResponse;
import com.peachfive.peachtalk.admin.dto.AdminDashboardResponse.Members;
import com.peachfive.peachtalk.admin.dto.AdminDashboardResponse.PlanMembers;
import com.peachfive.peachtalk.admin.dto.AdminDashboardResponse.Proactive;
import com.peachfive.peachtalk.admin.dto.AdminDashboardResponse.Subscriptions;
import com.peachfive.peachtalk.admin.dto.AdminDashboardResponse.Voice;
import com.peachfive.peachtalk.admin.repository.AdminDashboardQuery;
import com.peachfive.peachtalk.admin.repository.AdminDashboardQuery.MemberCounts;
import com.peachfive.peachtalk.admin.repository.AdminDashboardQuery.ProactiveCounts;
import com.peachfive.peachtalk.common.config.ClockConfig;
import com.peachfive.peachtalk.subscription.entity.Subscription;
import java.time.Clock;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

// 관리자 대시보드 집계 (S15P31C109-343). 읽기 전용이다
// 요청이 올 때마다 DB에서 바로 센다. 통계 테이블·집계 배치는 두지 않는다 (아키텍처 v10 결정: 베타 규모에서는 충분히 빠르다)
// 관리자인지는 여기서 보지 않는다. /api/admin/** 경로에서 SecurityConfig·AdminAccessInterceptor가 먼저 막는다 (329)
@Service
@Transactional(readOnly = true)
public class AdminDashboardService {

    private static final int RECENT_DAYS = 7;   // "최근 7일" = 오늘을 포함한 7일

    private final AdminDashboardQuery query;
    private final Clock clock;

    public AdminDashboardService(AdminDashboardQuery query, Clock clock) {
        this.query = query;
        this.clock = clock;
    }

    public AdminDashboardResponse getDashboard() {
        // 날짜 경계는 서비스 시간대(한국 시간)로 자른다. 하루 사용량(daily_usages)·구독 기간과 같은 기준
        OffsetDateTime now = OffsetDateTime.now(clock);
        LocalDate today = LocalDate.now(clock.withZone(ClockConfig.KST));
        OffsetDateTime todayStart = startOf(today);
        OffsetDateTime recentStart = startOf(today.minusDays(RECENT_DAYS - 1));
        OffsetDateTime monthStart = startOf(today.withDayOfMonth(1));
        OffsetDateTime nextMonthStart = startOf(today.withDayOfMonth(1).plusMonths(1));

        MemberCounts memberCounts = query.countMembers(todayStart);
        long notWithdrawn = memberCounts.active() + memberCounts.suspended();
        Members members = new Members(notWithdrawn, memberCounts.active(), memberCounts.suspended(),
                memberCounts.withdrawn(), memberCounts.joinedToday());

        // 매출 = 이번 달 승인 금액 − 이번 달 완료된 환불 (S15P31C109-387)
        // 환불은 완료된 달에서 뺀다: 지난달 결제를 이번 달에 환불하면 이번 달 매출이 줄어든다
        long refunded = query.sumCompletedRefunds(monthStart, nextMonthStart);
        Subscriptions subscriptions = new Subscriptions(
                countPlanMembers(notWithdrawn),
                query.sumApprovedPayments(monthStart, nextMonthStart) - refunded,
                refunded);

        ProactiveCounts proactiveCounts = query.countProactive(recentStart);
        Proactive proactive = new Proactive(proactiveCounts.sent(), proactiveCounts.replied(),
                proactiveCounts.skipped(), proactiveCounts.canceled(),
                proactiveCounts.sent() == 0 ? null : (double) proactiveCounts.replied() / proactiveCounts.sent());

        return new AdminDashboardResponse(
                now,
                members,
                subscriptions,
                query.countChat(todayStart),
                query.countCharacterUsage(recentStart),
                proactive,
                new Voice(query.sumTtsUsage(today)));
    }

    // 플랜별 이용 회원 수. 플랜 목록은 plans 테이블에서 읽는다 (플랜이 늘어도 코드를 고치지 않는다)
    // 유료 플랜: 살아 있는 자동 갱신 계약 수. 무료 플랜: 탈퇴하지 않은 회원 − 유료 회원
    private List<PlanMembers> countPlanMembers(long notWithdrawnMembers) {
        Map<String, Long> paidByPlan = query.countLiveContractsByPlan();
        long paidMembers = paidByPlan.values().stream().mapToLong(Long::longValue).sum();
        return query.findPlans().stream()
                .map(plan -> new PlanMembers(plan.code(), plan.name(),
                        Subscription.FREE_PLAN_CODE.equals(plan.code())
                                ? Math.max(0, notWithdrawnMembers - paidMembers)
                                : paidByPlan.getOrDefault(plan.code(), 0L)))
                .toList();
    }

    // 그 날짜의 한국 시간 0시
    private static OffsetDateTime startOf(LocalDate date) {
        return date.atStartOfDay(ClockConfig.KST).toOffsetDateTime();
    }
}
