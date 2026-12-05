package com.peachfive.peachtalk.subscription.controller;

import com.peachfive.peachtalk.common.security.LoginMember;
import com.peachfive.peachtalk.common.security.MemberAccessChecker;
import com.peachfive.peachtalk.subscription.dto.CreateOrderRequest;
import com.peachfive.peachtalk.subscription.dto.CreateOrderResponse;
import com.peachfive.peachtalk.subscription.dto.PaymentHistoryResponse;
import com.peachfive.peachtalk.subscription.service.PaymentHistoryService;
import com.peachfive.peachtalk.subscription.service.PaymentOrderService;
import jakarta.validation.Valid;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

// /api/payments/* (context-path /api). 모두 로그인 필요 (SecurityConfig 공개 주소에 없음)
@RestController
@RequestMapping("/payments")
public class PaymentController {

    private final PaymentOrderService paymentOrderService;
    private final PaymentHistoryService paymentHistoryService;
    private final MemberAccessChecker memberAccessChecker;

    public PaymentController(PaymentOrderService paymentOrderService, PaymentHistoryService paymentHistoryService,
                             MemberAccessChecker memberAccessChecker) {
        this.paymentOrderService = paymentOrderService;
        this.paymentHistoryService = paymentHistoryService;
        this.memberAccessChecker = memberAccessChecker;
    }

    // PAY-2 내 결제 내역. 탈퇴 회원은 401, 이용 제한 회원은 403
    // 기본값은 PaymentHistoryService.DEFAULT_PAGE·DEFAULT_SIZE와 같다 (어노테이션 값은 문자열이라 따로 적는다)
    // 범위 밖 값은 서비스에서 400 VALIDATION_FAILED, 숫자가 아니면 400 INVALID_REQUEST (GlobalExceptionHandler)
    @GetMapping
    public ResponseEntity<PaymentHistoryResponse> getMyPayments(@AuthenticationPrincipal LoginMember loginMember,
                                                                @RequestParam(defaultValue = "0") int page,
                                                                @RequestParam(defaultValue = "20") int size) {
        memberAccessChecker.checkUsable(loginMember.memberId());
        return ResponseEntity.ok(paymentHistoryService.getMyPayments(loginMember.memberId(), page, size));
    }

    // PAY-1 결제 주문 생성. 탈퇴 회원은 401, 이용 제한 회원은 403
    @PostMapping("/orders")
    public ResponseEntity<CreateOrderResponse> createOrder(@AuthenticationPrincipal LoginMember loginMember,
                                                           @Valid @RequestBody CreateOrderRequest request) {
        memberAccessChecker.checkUsable(loginMember.memberId());
        return ResponseEntity.ok(paymentOrderService.createOrder(loginMember.memberId(), request.planCode()));
    }
}
