package com.peachfive.peachtalk.subscription.service;

import com.peachfive.peachtalk.common.exception.BusinessException;
import com.peachfive.peachtalk.common.exception.ErrorCode;
import com.peachfive.peachtalk.common.security.MemberAccessChecker;
import com.peachfive.peachtalk.subscription.dto.ApprovedPayment;
import com.peachfive.peachtalk.subscription.dto.BillingPaymentRequest;
import com.peachfive.peachtalk.subscription.dto.IssuedCard;
import com.peachfive.peachtalk.subscription.dto.MySubscriptionResponse;
import com.peachfive.peachtalk.subscription.dto.StartSubscriptionRequest;
import com.peachfive.peachtalk.subscription.entity.AutoRenewal;
import com.peachfive.peachtalk.subscription.entity.BillingKey;
import com.peachfive.peachtalk.subscription.entity.Payment;
import com.peachfive.peachtalk.subscription.entity.PaymentCustomer;
import com.peachfive.peachtalk.subscription.entity.Plan;
import com.peachfive.peachtalk.subscription.entity.Subscription;
import com.peachfive.peachtalk.subscription.exception.PaymentDeclinedException;
import com.peachfive.peachtalk.subscription.exception.PaymentGatewayUnavailableException;
import com.peachfive.peachtalk.subscription.repository.AutoRenewalRepository;
import com.peachfive.peachtalk.subscription.repository.BillingKeyRepository;
import com.peachfive.peachtalk.subscription.repository.PaymentCustomerRepository;
import com.peachfive.peachtalk.subscription.repository.PaymentRepository;
import com.peachfive.peachtalk.subscription.repository.PlanRepository;
import com.peachfive.peachtalk.subscription.repository.SubscriptionRepository;
import java.time.Clock;
import java.time.Duration;
import java.time.OffsetDateTime;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

// SUB-4 구독 시작 (첫 결제)
// 주문(PAY-1)에서 정한 금액을 새 카드 또는 저장 카드로 결제하고, 승인되면 계약·결제·이용 기간을 저장한다
// 이용 제한 회원(403) 확인은 컨트롤러에서 MemberAccessChecker로 하고, 회원 잠금 뒤에 한 번 더 한다 (탈퇴와 동시 요청 대비)
//
// 같은 회원의 요청은 customerKey 행을 잠가서 한 번에 하나씩 처리한다 (버튼 연타, 다른 주문 동시 요청 모두)
//
// 거절(402)·통신 실패(502)는 예외로 응답하지만 저장한 것은 롤백하지 않는다 (noRollbackFor)
// - 거절: 결제 FAILED 기록과 새로 등록한 카드를 남긴다 (카드는 다음에 저장 카드로 다시 쓸 수 있다)
// - 통신 실패: 결제는 READY로 두고 새 카드는 남긴다. 실제 결과는 결과 복구(233)가 토스 조회로 맞춘다
@Service
public class SubscriptionStartService {

    private static final Logger log = LoggerFactory.getLogger(SubscriptionStartService.class);

    static final Duration ORDER_VALIDITY = Duration.ofMinutes(30);
    static final String INVALID_PAYMENT_INFO = "결제 정보가 올바르지 않습니다. 처음부터 다시 시도해 주세요.";
    static final String ONE_CARD_ONLY = "새 카드(authKey)와 저장된 카드(cardId) 중 하나만 보내 주세요.";

    private final PaymentCustomerRepository paymentCustomerRepository;
    private final PaymentRepository paymentRepository;
    private final PlanRepository planRepository;
    private final AutoRenewalRepository autoRenewalRepository;
    private final BillingKeyRepository billingKeyRepository;
    private final SubscriptionRepository subscriptionRepository;
    private final SubscriptionService subscriptionService;
    private final PaymentGateway paymentGateway;
    private final MemberAccessChecker memberAccessChecker;
    private final Clock clock;

    public SubscriptionStartService(PaymentCustomerRepository paymentCustomerRepository,
                                    PaymentRepository paymentRepository,
                                    PlanRepository planRepository,
                                    AutoRenewalRepository autoRenewalRepository,
                                    BillingKeyRepository billingKeyRepository,
                                    SubscriptionRepository subscriptionRepository,
                                    SubscriptionService subscriptionService,
                                    PaymentGateway paymentGateway,
                                    MemberAccessChecker memberAccessChecker,
                                    Clock clock) {
        this.paymentCustomerRepository = paymentCustomerRepository;
        this.paymentRepository = paymentRepository;
        this.planRepository = planRepository;
        this.autoRenewalRepository = autoRenewalRepository;
        this.billingKeyRepository = billingKeyRepository;
        this.subscriptionRepository = subscriptionRepository;
        this.subscriptionService = subscriptionService;
        this.paymentGateway = paymentGateway;
        this.memberAccessChecker = memberAccessChecker;
        this.clock = clock;
    }

    @Transactional(noRollbackFor = {PaymentDeclinedException.class, PaymentGatewayUnavailableException.class})
    public MySubscriptionResponse start(Long memberId, StartSubscriptionRequest request) {
        requireExactlyOneCard(request);

        // 1. 회원 잠금. customerKey가 없으면 주문(PAY-1)을 한 적이 없는 회원 → 주문도 없다
        PaymentCustomer customer = paymentCustomerRepository.findByIdForUpdate(memberId)
                .orElseThrow(() -> new BusinessException(ErrorCode.ORDER_NOT_FOUND));
        // 잠근 뒤 회원 상태를 다시 본다 (컨트롤러 확인 뒤 잠금을 기다리는 사이 탈퇴가 끝났을 수 있다)
        // 탈퇴도 같은 행을 잠그므로, 여기서 탈퇴가 안 보이면 이 요청이 끝날 때까지 탈퇴는 기다린다
        // 확인하지 않으면 탈퇴 회원에게 결제하고 새 계약을 만든다 (S15P31C109-231)
        memberAccessChecker.checkUsable(memberId);

        // 2. 주문 확인. 잠근 뒤에 읽으므로 앞선 요청이 끝낸 결과가 보인다
        Payment order = findMyFirstPaymentOrder(memberId, request.orderId());
        switch (order.getStatus()) {
            case APPROVED -> {
                // 이미 승인된 주문 (연타·재요청) → 같은 결과
                return subscriptionService.getMySubscription(memberId);
            }
            case FAILED -> throw new BusinessException(ErrorCode.PAYMENT_FAILED);   // 다른 카드는 새 주문으로
            case READY -> requireNotExpired(order);
        }

        // 3. 살아 있는 계약(해지 예약 포함)이 있으면 새로 시작할 수 없다
        if (autoRenewalRepository.findLiveByMemberId(memberId).isPresent()) {
            throw new BusinessException(ErrorCode.ALREADY_SUBSCRIBED);
        }

        // 4. 카드 준비
        BillingKey card = request.hasNewCard()
                ? registerNewCard(memberId, customer, request)
                : findMyCard(memberId, request.cardId());

        // 5. 결제 (주문 때 정한 금액)
        ApprovedPayment approved;
        try {
            approved = paymentGateway.payWithBillingKey(new BillingPaymentRequest(card.getBillingKey(),
                    customer.getCustomerKey(), order.getOrderId(), orderName(order), order.getAmount()));
        } catch (PaymentDeclinedException e) {
            order.fail(e.getProviderCode(), e.getProviderMessage());
            log.info("첫 결제 거절 memberId={} orderId={} code={}", memberId, order.getOrderId(), e.getProviderCode());
            throw e;
        } catch (PaymentGatewayUnavailableException e) {
            log.warn("첫 결제 결과 모름 (READY 유지) memberId={} orderId={}", memberId, order.getOrderId());
            throw e;
        }

        // 6. 승인 → 계약 → 결제 승인 기록 → 이용 기간
        // 이용 기간은 결제한 한국 날짜 0시부터 한 달 뒤 같은 날 0시까지
        OffsetDateTime paidAt = approved.approvedAt() != null ? approved.approvedAt() : OffsetDateTime.now(clock);
        OffsetDateTime periodStart = SubscriptionPeriods.startOfPaidDay(paidAt);
        OffsetDateTime periodEnd = SubscriptionPeriods.oneMonthAfter(periodStart);

        AutoRenewal contract = autoRenewalRepository.save(
                AutoRenewal.start(memberId, order.getPlanCode(), card.getId(), periodStart, periodEnd));
        order.approve(approved.providerPaymentKey(), paidAt, contract.getId(),
                approved.cardCompany(), approved.cardMaskedNumber());
        subscriptionRepository.save(
                Subscription.paid(memberId, order.getPlanCode(), order.getId(), periodStart, periodEnd));

        log.info("구독 시작 memberId={} orderId={} plan={} until={}", memberId, order.getOrderId(),
                order.getPlanCode(), periodEnd);
        return subscriptionService.getMySubscription(memberId);
    }

    private static void requireExactlyOneCard(StartSubscriptionRequest request) {
        if (request.hasNewCard() == request.hasSavedCard()) {
            throw new BusinessException(ErrorCode.VALIDATION_FAILED, ONE_CARD_ONLY);
        }
    }

    // 내 첫 결제 주문. 없거나 남의 주문이거나 갱신 결제면 모두 "없음" (남의 주문이 있는지 알리지 않는다)
    private Payment findMyFirstPaymentOrder(Long memberId, String orderId) {
        return paymentRepository.findByOrderId(orderId)
                .filter(p -> p.isOwnedBy(memberId) && p.isFirstPayment())
                .orElseThrow(() -> new BusinessException(ErrorCode.ORDER_NOT_FOUND));
    }

    // 주문 후 30분이 지나면 처음부터 다시 (새 주문)
    private void requireNotExpired(Payment order) {
        if (order.getCreatedAt().plus(ORDER_VALIDITY).isBefore(OffsetDateTime.now(clock))) {
            throw new BusinessException(ErrorCode.VALIDATION_FAILED, INVALID_PAYMENT_INFO);
        }
    }

    // 새 카드: 토스에 빌링키 발급 → 저장
    // customerKey는 카드 등록창을 열 때 쓴 값과 같아야 한다. 회원의 키와 다르면 토스에 보내기 전에 막는다
    private BillingKey registerNewCard(Long memberId, PaymentCustomer customer, StartSubscriptionRequest request) {
        if (!customer.getCustomerKey().equals(request.customerKey())) {
            throw new BusinessException(ErrorCode.VALIDATION_FAILED, INVALID_PAYMENT_INFO);
        }
        IssuedCard issued = paymentGateway.issueBillingKey(customer.getCustomerKey(), request.authKey());
        return billingKeyRepository.save(
                new BillingKey(memberId, issued.billingKey(), issued.cardCompany(), issued.cardMaskedNumber()));
    }

    // 저장 카드: 내 카드만 (남의 카드도 "없음")
    private BillingKey findMyCard(Long memberId, Long cardId) {
        return billingKeyRepository.findByIdAndMemberId(cardId, memberId)
                .orElseThrow(() -> new BusinessException(ErrorCode.CARD_NOT_FOUND));
    }

    // 주문 뒤 판매가 중지돼도 이미 만든 주문은 결제할 수 있으므로 판매 여부와 상관없이 읽는다
    private String orderName(Payment order) {
        Plan plan = planRepository.findById(order.getPlanCode())
                .orElseThrow(() -> new IllegalStateException("주문의 플랜이 없습니다. plan=" + order.getPlanCode()));
        return PaymentOrderService.orderName(plan);
    }
}
