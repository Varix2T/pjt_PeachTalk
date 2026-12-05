package com.peachfive.peachtalk.admin.controller;

import com.peachfive.peachtalk.admin.dto.AdminPageResponse;
import com.peachfive.peachtalk.admin.dto.AdminProactivePlanResponse;
import com.peachfive.peachtalk.admin.service.AdminProactivePlanService;
import com.peachfive.peachtalk.proactive.entity.ProactivePlanStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 관리자 선제발화 계획·발송 내역 조회 (S15P31C109-362). 읽기 전용이라 GET만 있다.
 * /admin/ 으로 시작하는 경로라 자동으로 관리자 전용이다 (SecurityConfig.ADMIN_PATH_PATTERN, 329).
 */
@RestController
@RequestMapping("/admin/proactive-plans")
public class AdminProactivePlanController {

    private final AdminProactivePlanService adminProactivePlanService;

    public AdminProactivePlanController(AdminProactivePlanService adminProactivePlanService) {
        this.adminProactivePlanService = adminProactivePlanService;
    }

    // status: PLANNED·SENT·SKIPPED·CANCELED (선택). 없으면 보낼 예정(PLANNED)
    // PLANNED는 보낼 시각이 빠른 순, 나머지는 최근 순
    @GetMapping
    public AdminPageResponse<AdminProactivePlanResponse> getPlans(
            @RequestParam(required = false) ProactivePlanStatus status,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size) {
        return adminProactivePlanService.getPlans(status, page, size);
    }
}
