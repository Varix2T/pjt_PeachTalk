package com.peachfive.peachtalk.subscription.controller;

import com.peachfive.peachtalk.common.security.LoginMember;
import com.peachfive.peachtalk.common.security.MemberAccessChecker;
import com.peachfive.peachtalk.subscription.dto.MySubscriptionResponse;
import com.peachfive.peachtalk.subscription.dto.StartSubscriptionRequest;
import com.peachfive.peachtalk.subscription.dto.TerminatePreviewResponse;
import com.peachfive.peachtalk.subscription.dto.TerminateResponse;
import com.peachfive.peachtalk.subscription.dto.TodayUsageResponse;
import com.peachfive.peachtalk.subscription.service.SubscriptionCancelService;
import com.peachfive.peachtalk.subscription.service.SubscriptionService;
import com.peachfive.peachtalk.subscription.service.SubscriptionStartService;
import com.peachfive.peachtalk.subscription.service.SubscriptionTerminateService;
import com.peachfive.peachtalk.subscription.service.UsageService;
import jakarta.validation.Valid;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

// /api/subscriptions/* (context-path /api). 모두 로그인 필요 (SecurityConfig 공개 주소에 없음)
// 탈퇴 회원은 401, 이용 제한 회원은 403
@RestController
@RequestMapping("/subscriptions")
public class SubscriptionController {

    private final SubscriptionService subscriptionService;
    private final SubscriptionStartService subscriptionStartService;
    private final SubscriptionCancelService subscriptionCancelService;
    private final SubscriptionTerminateService subscriptionTerminateService;
    private final UsageService usageService;
    private final MemberAccessChecker memberAccessChecker;

    public SubscriptionController(SubscriptionService subscriptionService,
                                  SubscriptionStartService subscriptionStartService,
                                  SubscriptionCancelService subscriptionCancelService,
                                  SubscriptionTerminateService subscriptionTerminateService,
                                  UsageService usageService,
                                  MemberAccessChecker memberAccessChecker) {
        this.subscriptionService = subscriptionService;
        this.subscriptionStartService = subscriptionStartService;
        this.subscriptionCancelService = subscriptionCancelService;
        this.subscriptionTerminateService = subscriptionTerminateService;
        this.usageService = usageService;
        this.memberAccessChecker = memberAccessChecker;
    }

    // SUB-4 구독 시작 (첫 결제). 응답은 내 구독 조회(SUB-2)와 같은 모양
    @PostMapping
    public ResponseEntity<MySubscriptionResponse> start(@AuthenticationPrincipal LoginMember loginMember,
                                                        @Valid @RequestBody StartSubscriptionRequest request) {
        memberAccessChecker.checkUsable(loginMember.memberId());
        return ResponseEntity.ok(subscriptionStartService.start(loginMember.memberId(), request));
    }

    // SUB-2 내 구독 조회
    @GetMapping("/me")
    public ResponseEntity<MySubscriptionResponse> getMySubscription(@AuthenticationPrincipal LoginMember loginMember) {
        memberAccessChecker.checkUsable(loginMember.memberId());
        return ResponseEntity.ok(subscriptionService.getMySubscription(loginMember.memberId()));
    }

    // SUB-3 오늘 사용량 조회 (S15P31C109-222)
    @GetMapping("/me/usage")
    public ResponseEntity<TodayUsageResponse> getTodayUsage(@AuthenticationPrincipal LoginMember loginMember) {
        memberAccessChecker.checkUsable(loginMember.memberId());
        return ResponseEntity.ok(usageService.getTodayUsage(loginMember.memberId()));
    }

    // SUB-5 구독 해지 (요청 본문 없음). 응답은 내 구독 조회(SUB-2)와 같은 모양
    @PostMapping("/me/cancel")
    public ResponseEntity<MySubscriptionResponse> cancel(@AuthenticationPrincipal LoginMember loginMember) {
        memberAccessChecker.checkUsable(loginMember.memberId());
        return ResponseEntity.ok(subscriptionCancelService.cancel(loginMember.memberId()));
    }

    // SUB-6 즉시 해지 (S15P31C109-385, 요청 본문 없음). 계약을 바로 끝내고 남은 기간을 환불한다
    // 트랜잭션은 서비스가 단계마다 따로 연다 (토스 호출 중에 회원 잠금을 쥐지 않도록)
    @PostMapping("/me/terminate")
    public ResponseEntity<TerminateResponse> terminate(@AuthenticationPrincipal LoginMember loginMember) {
        memberAccessChecker.checkUsable(loginMember.memberId());
        return ResponseEntity.ok(subscriptionTerminateService.terminate(loginMember.memberId()));
    }

    // SUB-7 즉시 해지 환불 미리보기 (S15P31C109-385). 계산만 한다
    @GetMapping("/me/terminate/preview")
    public ResponseEntity<TerminatePreviewResponse> previewTerminate(@AuthenticationPrincipal LoginMember loginMember) {
        memberAccessChecker.checkUsable(loginMember.memberId());
        return ResponseEntity.ok(subscriptionTerminateService.preview(loginMember.memberId()));
    }
}
