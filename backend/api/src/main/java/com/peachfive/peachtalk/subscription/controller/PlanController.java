package com.peachfive.peachtalk.subscription.controller;

import com.peachfive.peachtalk.subscription.dto.PlanListResponse;
import com.peachfive.peachtalk.subscription.service.PlanService;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

// /api/plans (context-path /api). 로그인 필요 (SecurityConfig 공개 주소에 없음)
// 회원 정보와 상관없는 목록이라 이용 제한 확인(403)은 하지 않는다
@RestController
@RequestMapping("/plans")
public class PlanController {

    private final PlanService planService;

    public PlanController(PlanService planService) {
        this.planService = planService;
    }

    // SUB-1 플랜 목록
    @GetMapping
    public ResponseEntity<PlanListResponse> getPlans() {
        return ResponseEntity.ok(planService.getPlans());
    }
}
