package com.peachfive.peachtalk.subscription.service;

import com.peachfive.peachtalk.common.config.ClockConfig;
import com.peachfive.peachtalk.common.exception.BusinessException;
import com.peachfive.peachtalk.common.exception.ErrorCode;
import com.peachfive.peachtalk.subscription.dto.CreateOrderResponse;
import com.peachfive.peachtalk.subscription.entity.Payment;
import com.peachfive.peachtalk.subscription.entity.PaymentCustomer;
import com.peachfive.peachtalk.subscription.entity.Plan;
import com.peachfive.peachtalk.subscription.entity.Subscription;
import com.peachfive.peachtalk.subscription.repository.AutoRenewalRepository;
import com.peachfive.peachtalk.subscription.repository.PaymentCustomerRepository;
import com.peachfive.peachtalk.subscription.repository.PaymentRepository;
import com.peachfive.peachtalk.subscription.repository.PlanRepository;
import java.time.Clock;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

// PAY-1 결제 주문 생성
// 결제할 플랜·금액을 서버가 정해 READY 결제로 저장해 둔다. 실제 결제는 구독 시작(SUB-4)에서 한다
// 금액은 이때의 플랜 가격으로 고정된다 → 주문 뒤 가격이 바뀌어도 주문 금액으로 결제
// 이용 제한 회원(403) 확인은 컨트롤러에서 MemberAccessChecker로 한다
@Service
public class PaymentOrderService {

    private static final DateTimeFormatter ORDER_DATE = DateTimeFormatter.BASIC_ISO_DATE;   // 20261102
    private static final int ORDER_RANDOM_LENGTH = 12;

    private final PlanRepository planRepository;
    private final AutoRenewalRepository autoRenewalRepository;
    private final PaymentCustomerRepository paymentCustomerRepository;
    private final PaymentRepository paymentRepository;
    private final PaymentGateway paymentGateway;
    private final Clock clock;

    public PaymentOrderService(PlanRepository planRepository,
                               AutoRenewalRepository autoRenewalRepository,
                               PaymentCustomerRepository paymentCustomerRepository,
                               PaymentRepository paymentRepository,
                               PaymentGateway paymentGateway,
                               Clock clock) {
        this.planRepository = planRepository;
        this.autoRenewalRepository = autoRenewalRepository;
        this.paymentCustomerRepository = paymentCustomerRepository;
        this.paymentRepository = paymentRepository;
        this.paymentGateway = paymentGateway;
        this.clock = clock;
    }

    @Transactional
    public CreateOrderResponse createOrder(Long memberId, String planCode) {
        if (Subscription.FREE_PLAN_CODE.equals(planCode)) {
            throw new BusinessException(ErrorCode.VALIDATION_FAILED, "Free 플랜은 결제할 수 없습니다.");
        }
        Plan plan = planRepository.findByCodeAndActiveTrue(planCode)
                .orElseThrow(() -> new BusinessException(ErrorCode.PLAN_NOT_FOUND));

        // 살아 있는 계약(해지 예약 포함)이 있으면 새로 구독할 수 없다. 플랜 변경은 다른 기능
        if (autoRenewalRepository.findLiveByMemberId(memberId).isPresent()) {
            throw new BusinessException(ErrorCode.ALREADY_SUBSCRIBED);
        }

        String customerKey = getOrIssueCustomerKey(memberId);

        Payment order = paymentRepository.save(new Payment(memberId, newOrderId(clock), paymentGateway.providerName(),
                plan.getCode(), plan.getMonthlyPrice()));

        return new CreateOrderResponse(order.getOrderId(), orderName(plan), plan.getCode(), order.getAmount(),
                customerKey);
    }

    // 회원의 customerKey. 처음 결제하는 회원이면 이때 만든다
    // 버튼을 두 번 눌러 주문이 동시에 와도 오류 없이 둘 다 같은 키를 쓴다 (먼저 넣은 쪽 값)
    private String getOrIssueCustomerKey(Long memberId) {
        paymentCustomerRepository.insertIfAbsent(memberId, PaymentCustomer.issue(memberId).getCustomerKey());
        return paymentCustomerRepository.findById(memberId)
                .map(PaymentCustomer::getCustomerKey)
                .orElseThrow(() -> new IllegalStateException("customerKey를 만들지 못했습니다. memberId=" + memberId));
    }

    // ord_20261102_9f3a2c71b4e8 (한국 날짜 + 무작위 12자). 토스 규칙(영문·숫자·-·_, 6~64자)에 맞는다
    // 자동 갱신 결제(SubscriptionRenewalService)도 같은 규칙으로 만든다
    // 무작위인 이유: 팀원들이 같은 토스 테스트 키를 쓰므로, 계약 ID처럼 DB마다 겹치는 값으로 만들면 남의 주문과 부딪힌다
    static String newOrderId(Clock clock) {
        String date = LocalDate.now(clock.withZone(ClockConfig.KST)).format(ORDER_DATE);
        String random = UUID.randomUUID().toString().replace("-", "").substring(0, ORDER_RANDOM_LENGTH);
        return "ord_" + date + "_" + random;
    }

    // 피치톡 Pro 1개월. 플랜 이름은 DB에서 읽는다. 구독 시작(결제 요청)에서도 같은 이름을 쓴다
    static String orderName(Plan plan) {
        return "피치톡 " + plan.getName() + " 1개월";
    }
}
