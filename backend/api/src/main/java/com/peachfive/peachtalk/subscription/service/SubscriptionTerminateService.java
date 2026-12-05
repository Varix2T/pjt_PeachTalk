package com.peachfive.peachtalk.subscription.service;

import com.peachfive.peachtalk.common.config.ClockConfig;
import com.peachfive.peachtalk.common.exception.BusinessException;
import com.peachfive.peachtalk.common.exception.ErrorCode;
import com.peachfive.peachtalk.subscription.dto.TerminatePreviewResponse;
import com.peachfive.peachtalk.subscription.dto.TerminateResponse;
import com.peachfive.peachtalk.subscription.entity.AutoRenewal;
import com.peachfive.peachtalk.subscription.entity.AutoRenewalEndType;
import com.peachfive.peachtalk.subscription.entity.AutoRenewalStatus;
import com.peachfive.peachtalk.subscription.entity.Payment;
import com.peachfive.peachtalk.subscription.entity.PaymentRefund;
import com.peachfive.peachtalk.subscription.entity.PaymentRefundStatus;
import com.peachfive.peachtalk.subscription.entity.PaymentStatus;
import com.peachfive.peachtalk.subscription.entity.Subscription;
import com.peachfive.peachtalk.subscription.repository.AutoRenewalRepository;
import com.peachfive.peachtalk.subscription.repository.PaymentCustomerRepository;
import com.peachfive.peachtalk.subscription.repository.PaymentRefundRepository;
import com.peachfive.peachtalk.subscription.repository.PaymentRepository;
import com.peachfive.peachtalk.subscription.repository.SubscriptionRepository;
import java.time.Clock;
import java.time.OffsetDateTime;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

// SUB-6 즉시 해지·SUB-7 환불 미리보기 (S15P31C109-385)
// SUB-5(해지 예약)와 달리 계약을 바로 끝내고 해지한 이용 기간의 남은 날만큼 토스 부분 취소로 돌려준다
// 이용 제한 회원(403) 확인은 컨트롤러에서 MemberAccessChecker로 한다
//
// 즉시 해지는 자동 갱신(226)과 같은 3단계로 처리한다
//  1. 해지 (트랜잭션 안, 회원 잠금): 계약 ENDED(TERMINATED) · 이용 기간 끝을 지금으로 · 환불 REQUESTED 저장 → 커밋
//     계약을 먼저 끝내므로 이 뒤로는 갱신 결제가 생기지 않고, 해지를 다시 눌러도 409라 두 번 환불할 수 없다
//  2. 환불 (트랜잭션 밖, 잠금 없음): 토스 부분 취소 (환불 기록의 멱등키)
//  3. 반영 (새 트랜잭션, 환불 행 잠금): 완료 DONE / 거절 FAILED. 응답을 모르면 REQUESTED로 두고 RefundRecoveryService(386)가 같은 키로 다시 요청한다
//  2·3단계는 PaymentRefundProcessor가 맡는다 (RefundRecoveryService와 같은 코드)
// 토스 쪽 결과는 오류로 돌려주지 않고 응답의 refund.status로 알린다 (계약은 이미 끝났다)
@Service
public class SubscriptionTerminateService {

    private static final Logger log = LoggerFactory.getLogger(SubscriptionTerminateService.class);

    private final PaymentCustomerRepository paymentCustomerRepository;
    private final AutoRenewalRepository autoRenewalRepository;
    private final SubscriptionRepository subscriptionRepository;
    private final PaymentRepository paymentRepository;
    private final PaymentRefundRepository paymentRefundRepository;
    private final PaymentRefundProcessor paymentRefundProcessor;
    private final SubscriptionService subscriptionService;
    private final Clock clock;
    // 1단계를 따로 커밋한다 (토스를 부르는 동안 회원 잠금을 쥐지 않도록). 갱신·탈퇴 정리와 같은 방식
    private final TransactionTemplate newTransaction;

    public SubscriptionTerminateService(PaymentCustomerRepository paymentCustomerRepository,
                                        AutoRenewalRepository autoRenewalRepository,
                                        SubscriptionRepository subscriptionRepository,
                                        PaymentRepository paymentRepository,
                                        PaymentRefundRepository paymentRefundRepository,
                                        PaymentRefundProcessor paymentRefundProcessor,
                                        SubscriptionService subscriptionService,
                                        Clock clock,
                                        PlatformTransactionManager transactionManager) {
        this.paymentCustomerRepository = paymentCustomerRepository;
        this.autoRenewalRepository = autoRenewalRepository;
        this.subscriptionRepository = subscriptionRepository;
        this.paymentRepository = paymentRepository;
        this.paymentRefundRepository = paymentRefundRepository;
        this.paymentRefundProcessor = paymentRefundProcessor;
        this.subscriptionService = subscriptionService;
        this.clock = clock;
        this.newTransaction = new TransactionTemplate(transactionManager);
        this.newTransaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    // SUB-7: 지금 해지하면 얼마를 돌려받는지 계산만 한다
    @Transactional(readOnly = true)
    public TerminatePreviewResponse preview(Long memberId) {
        Target target = findTarget(memberId, OffsetDateTime.now(clock));
        RefundCalculator.Quote quote = target.quote();
        return new TerminatePreviewResponse(target.contract().getPlanCode(), target.payment().getAmount(),
                kst(target.period().getStartedAt()), kst(target.period().getExpiresAt()),
                quote.remainingDays(), quote.totalDays(), quote.refundAmount());
    }

    // SUB-6: 즉시 해지. 트랜잭션은 단계마다 따로 연다 (위 설명)
    public TerminateResponse terminate(Long memberId) {
        // 1. 해지
        Prepared prepared = newTransaction.execute(status -> prepare(memberId));
        if (prepared.refundId() == null) {
            return new TerminateResponse(subscriptionService.getMySubscription(memberId), null);
        }

        // 2·3. 환불 요청과 반영 (RefundRecoveryService와 같은 처리)
        PaymentRefundStatus status = paymentRefundProcessor.process(prepared.refundTarget());
        TerminateResponse.Refund refund = new TerminateResponse.Refund(prepared.refundId(), prepared.amount(), status);
        return new TerminateResponse(subscriptionService.getMySubscription(memberId), refund);
    }

    // 1단계. 회원 행을 잠그고 처리한다 (구독 시작·해지 예약·갱신·탈퇴와 같은 잠금)
    // → 해지 연타는 두 번째가 409 NO_PAID_SUBSCRIPTION, 갱신과 겹쳐도 하나씩 처리된다
    // 다음 회차 갱신 결제가 READY면 409 RENEWAL_PAYMENT_IN_PROGRESS (탈퇴와 같은 규칙, 226)
    // - 갱신은 READY를 이 잠금 안에서 커밋한 뒤 토스를 부르므로, 잠근 뒤 READY가 안 보이면 결제도 시작되지 않은 것이다
    // - 해지한 뒤에 갱신 결제가 승인되면 안 된다. 갱신 결과가 반영되면(보통 다음 실행) 다시 해지할 수 있다
    private Prepared prepare(Long memberId) {
        // customerKey가 없으면 결제한 적 없는 회원 → 계약도 없다
        paymentCustomerRepository.findByIdForUpdate(memberId)
                .orElseThrow(() -> new BusinessException(ErrorCode.NO_PAID_SUBSCRIPTION));
        OffsetDateTime now = OffsetDateTime.now(clock);
        Target target = findTarget(memberId, now);
        AutoRenewal contract = target.contract();
        Subscription period = target.period();
        Payment payment = target.payment();
        RefundCalculator.Quote quote = target.quote();

        paymentRepository.findActiveForPeriod(contract.getId(), contract.getCurrentPeriodNo() + 1)
                .filter(next -> next.getStatus() == PaymentStatus.READY)
                .ifPresent(next -> {
                    log.info("갱신 결제 처리 중이라 즉시 해지 거절 memberId={} contractId={} orderId={}",
                            memberId, contract.getId(), next.getOrderId());
                    throw new BusinessException(ErrorCode.RENEWAL_PAYMENT_IN_PROGRESS);
                });

        AutoRenewalStatus before = contract.getStatus();
        OffsetDateTime originalEnd = period.getExpiresAt();
        contract.end(AutoRenewalEndType.TERMINATED, now);
        // 기간이 이미 끝났으면(갱신 대기 중) 당길 게 없다
        if (now.isAfter(period.getStartedAt()) && now.isBefore(originalEnd)) {
            period.endNow(now);
        }

        if (!quote.hasRefund()) {
            log.info("즉시 해지(환불 없음) memberId={} contractId={} 이전상태={} 남은일수={}",
                    memberId, contract.getId(), before, quote.remainingDays());
            return Prepared.withoutRefund();
        }
        if (payment.getStatus() != PaymentStatus.APPROVED || payment.getProviderPaymentKey() == null) {
            // 이용 기간은 승인된 결제로만 생긴다. 아니면 데이터가 깨진 것이라 롤백한다 (500)
            throw new IllegalStateException("환불할 결제가 승인 상태가 아닙니다. paymentId=" + payment.getId()
                    + ", status=" + payment.getStatus());
        }
        PaymentRefund refund = paymentRefundRepository.save(PaymentRefund.request(payment.getId(), memberId,
                contract.getId(), quote.refundAmount(), quote.remainingDays(), quote.totalDays(), originalEnd, now));
        log.info("즉시 해지 memberId={} contractId={} 이전상태={} refundId={} 환불액={} 남은일수={}/{}",
                memberId, contract.getId(), before, refund.getId(), refund.getAmount(),
                quote.remainingDays(), quote.totalDays());
        return new Prepared(refund.getId(), refund.getAmount(), payment.getProviderPaymentKey(),
                refund.getIdempotencyKey());
    }

    // 해지 대상: 살아 있는 계약 + 가장 늦게 끝나는 유료 이용 기간 + 그 기간의 결제
    // 기간이 이미 끝났으면(갱신 대기 중, 299) 그 기간으로 계산해 남은 일수 0 → 환불 없음
    // 살아 있는 계약에는 항상 이용 기간이 있다 (구독 시작·갱신·첫 결제 복구가 같은 트랜잭션에서 만든다).
    // 없으면 데이터가 깨진 것이라 500으로 둔다
    Target findTarget(Long memberId, OffsetDateTime now) {
        AutoRenewal contract = autoRenewalRepository.findLiveByMemberId(memberId)
                .orElseThrow(() -> new BusinessException(ErrorCode.NO_PAID_SUBSCRIPTION));
        Subscription period = subscriptionRepository
                .findFirstByMemberIdAndPlanCodeNotOrderByExpiresAtDesc(memberId, Subscription.FREE_PLAN_CODE)
                .orElseThrow(() -> new IllegalStateException(
                        "살아 있는 계약에 유료 이용 기간이 없습니다. memberId=" + memberId + ", contractId=" + contract.getId()));
        Payment payment = paymentRepository.findById(period.getPaymentId())
                .filter(p -> p.isOwnedBy(memberId))
                .orElseThrow(() -> new IllegalStateException(
                        "이용 기간의 결제가 없습니다. memberId=" + memberId + ", subscriptionId=" + period.getId()));
        RefundCalculator.Quote quote = RefundCalculator.quote(payment.getAmount(),
                period.getStartedAt(), period.getExpiresAt(), now);
        return new Target(contract, period, payment, quote);
    }

    record Target(AutoRenewal contract, Subscription period, Payment payment, RefundCalculator.Quote quote) {
    }

    // 1단계 결과. 환불이 없으면 refundId가 null
    private record Prepared(Long refundId, int amount, String providerPaymentKey, String idempotencyKey) {

        static Prepared withoutRefund() {
            return new Prepared(null, 0, null, null);
        }

        PaymentRefundProcessor.Target refundTarget() {
            return new PaymentRefundProcessor.Target(refundId, amount, providerPaymentKey, idempotencyKey);
        }
    }

    // 앱에 내보내는 시각은 한국 시간(+09:00)으로 맞춘다 (SubscriptionService와 같음)
    private static OffsetDateTime kst(OffsetDateTime time) {
        return time == null ? null : time.atZoneSameInstant(ClockConfig.KST).toOffsetDateTime();
    }
}
