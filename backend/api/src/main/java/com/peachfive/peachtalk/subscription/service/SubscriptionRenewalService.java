package com.peachfive.peachtalk.subscription.service;

import com.peachfive.peachtalk.common.security.MemberAccessChecker;
import com.peachfive.peachtalk.subscription.dto.ApprovedPayment;
import com.peachfive.peachtalk.subscription.dto.BillingPaymentRequest;
import com.peachfive.peachtalk.subscription.dto.PaymentLookup;
import com.peachfive.peachtalk.subscription.entity.AutoRenewal;
import com.peachfive.peachtalk.subscription.entity.AutoRenewalEndType;
import com.peachfive.peachtalk.subscription.entity.AutoRenewalStatus;
import com.peachfive.peachtalk.subscription.entity.BillingKey;
import com.peachfive.peachtalk.subscription.entity.Payment;
import com.peachfive.peachtalk.subscription.entity.PaymentCustomer;
import com.peachfive.peachtalk.subscription.entity.PaymentStatus;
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
import java.time.OffsetDateTime;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

// 정기결제 자동 갱신 (S15P31C109-226). SubscriptionRenewalScheduler가 주기마다 부르고, 테스트는 직접 부른다
// 기간이 끝난 살아 있는 계약을 찾아 한 건씩 처리한다
// - 해지 예약·이용 제한 회원·판매 중지 플랜: 결제 없이 종료(EXPIRED)
// - 그 밖의 ACTIVE: 갱신 결제 후 기간 연장, 거절이면 종료(PAYMENT_FAILED)
//
// 같은 회원의 구독 시작·해지·카드 삭제·탈퇴와 같은 잠금(payment_customers 행)을 잡고 처리한다
// → 해지·탈퇴와 동시에 와도 하나씩 처리되고, 잠근 뒤 계약을 다시 읽으므로 앞선 처리 결과를 보고 판단한다
@Service
public class SubscriptionRenewalService {

    private static final Logger log = LoggerFactory.getLogger(SubscriptionRenewalService.class);

    // 결제 조회로 거절·취소를 알게 된 경우 payments.failure_code에 남기는 값 (토스 거절 코드와 구분)
    static final String LOOKUP_FAILED_CODE = "LOOKUP_FAILED";
    static final String LOOKUP_CANCELED_CODE = "LOOKUP_CANCELED";
    // 남은 READY를 확인해 보니 토스에 기록이 없고, 그 사이 해지 예약 등으로 다시 결제하지 않은 경우
    static final String NOT_CHARGED_CODE = "RENEWAL_NOT_CHARGED";

    // 계약 한 건을 처리한 결과 (실행 로그의 건수 집계용)
    public enum Outcome {
        RENEWED,          // 갱신 결제 승인 → 기간 연장
        EXPIRED,          // 결제 없이 종료 (해지 예약 만료·이용 제한 회원·판매 중지 플랜)
        PAYMENT_FAILED,   // 갱신 결제 거절 → 종료
        PENDING,          // 결제 결과를 아직 모름 (통신 실패·처리 중). 다음 실행 때 다시 확인
        SKIPPED           // 처리할 것 없음 (그 사이 다른 처리가 끝냈거나 기간이 아직 남음)
    }

    // 준비 단계 결과
    // - 결제 없이 끝났으면 outcome만
    // - 결제할 차례면 READY 결제 ID와 토스에 보낼 결제 요청
    //   confirmFirst: 지난 실행에서 남은 READY → 결제하기 전에 토스 조회로 결과부터 확인한다
    //   chargeAllowed: 조회해서 결제 기록이 없을 때 다시 결제해도 되는지 (해지 예약·이용 제한·판매 중지면 false)
    private record Prepared(Outcome outcome, Long paymentId, BillingPaymentRequest request,
                            boolean confirmFirst, boolean chargeAllowed) {

        static Prepared finished(Outcome outcome) {
            return new Prepared(outcome, null, null, false, false);
        }

        static Prepared charge(Long paymentId, BillingPaymentRequest request) {
            return new Prepared(null, paymentId, request, false, true);
        }

        static Prepared confirm(Long paymentId, BillingPaymentRequest request, boolean chargeAllowed) {
            return new Prepared(null, paymentId, request, true, chargeAllowed);
        }

        boolean needsCharge() {
            return request != null;
        }
    }

    // 결제 단계 결과 (토스 결제 응답 또는 결제 조회 결과)
    private record ChargeResult(Kind kind, ApprovedPayment approved, String failureCode, String failureMessage) {

        enum Kind {
            APPROVED,      // 승인됨 → 기간 연장
            DECLINED,      // 거절·취소됨 → 계약 종료(PAYMENT_FAILED)
            NOT_CHARGED,   // 결제 기록이 없고 다시 결제하지도 않음 → 결제 실패 처리 후 계약 종료(EXPIRED)
            UNKNOWN        // 통신 실패·처리 중 → READY 그대로, 다음 실행 때 다시 확인
        }

        static ChargeResult approved(ApprovedPayment approved) {
            return new ChargeResult(Kind.APPROVED, approved, null, null);
        }

        static ChargeResult declined(String code, String message) {
            return new ChargeResult(Kind.DECLINED, null, code, message);
        }

        static ChargeResult notCharged() {
            return new ChargeResult(Kind.NOT_CHARGED, null, null, null);
        }

        static ChargeResult unknown() {
            return new ChargeResult(Kind.UNKNOWN, null, null, null);
        }
    }

    private final AutoRenewalRepository autoRenewalRepository;
    private final PaymentCustomerRepository paymentCustomerRepository;
    private final PaymentRepository paymentRepository;
    private final PlanRepository planRepository;
    private final BillingKeyRepository billingKeyRepository;
    private final SubscriptionRepository subscriptionRepository;
    private final PaymentGateway paymentGateway;
    private final MemberAccessChecker memberAccessChecker;
    private final Clock clock;
    // 계약마다 각자의 트랜잭션. 스케줄러 스레드에는 트랜잭션이 없지만, 누가 불러도 따로 커밋되도록 항상 새로 연다
    private final TransactionTemplate newTransaction;

    public SubscriptionRenewalService(AutoRenewalRepository autoRenewalRepository,
                                      PaymentCustomerRepository paymentCustomerRepository,
                                      PaymentRepository paymentRepository,
                                      PlanRepository planRepository,
                                      BillingKeyRepository billingKeyRepository,
                                      SubscriptionRepository subscriptionRepository,
                                      PaymentGateway paymentGateway,
                                      MemberAccessChecker memberAccessChecker,
                                      Clock clock,
                                      PlatformTransactionManager transactionManager) {
        this.autoRenewalRepository = autoRenewalRepository;
        this.paymentCustomerRepository = paymentCustomerRepository;
        this.paymentRepository = paymentRepository;
        this.planRepository = planRepository;
        this.billingKeyRepository = billingKeyRepository;
        this.subscriptionRepository = subscriptionRepository;
        this.paymentGateway = paymentGateway;
        this.memberAccessChecker = memberAccessChecker;
        this.clock = clock;
        this.newTransaction = new TransactionTemplate(transactionManager);
        this.newTransaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    // 기간이 끝난 계약을 모두 처리하고 결과별 건수를 돌려준다
    // 계약마다 각자의 트랜잭션으로 처리하므로 여기에는 트랜잭션을 걸지 않는다
    // 한 건이 예상 못 한 오류로 실패해도 로그만 남기고 다음 건을 처리한다 (실패한 건은 다음 실행 때 다시 대상이 된다)
    public Map<Outcome, Integer> renewDueContracts() {
        List<Long> dueIds = autoRenewalRepository.findDueIds(OffsetDateTime.now(clock));
        Map<Outcome, Integer> counts = new EnumMap<>(Outcome.class);
        if (dueIds.isEmpty()) {
            return counts;
        }

        int errors = 0;
        for (Long contractId : dueIds) {
            try {
                counts.merge(process(contractId), 1, Integer::sum);
            } catch (RuntimeException e) {
                errors++;
                log.warn("자동 갱신 처리 실패 contractId={}", contractId, e);
            }
        }
        log.info("자동 갱신 실행 대상={} 결과={} 오류={}", dueIds.size(), counts, errors);
        return counts;
    }

    // 계약 한 건 처리. 기간이 끝나지 않았거나 이미 끝난 계약이면 아무것도 하지 않는다 (SKIPPED)
    // 잠글 회원 ID를 먼저 알아야 하므로 계약을 한 번 읽고, 잠근 뒤 새 트랜잭션에서 다시 읽어 판단한다
    // 테스트는 다른 계약을 건드리지 않도록 renewDueContracts 대신 이 메서드를 직접 부른다
    public Outcome process(Long contractId) {
        Optional<Long> memberId = autoRenewalRepository.findById(contractId).map(AutoRenewal::getMemberId);
        if (memberId.isEmpty()) {
            return Outcome.SKIPPED;
        }
        // 1. 준비 (트랜잭션 안, 회원 잠금): 결제 없이 끝내거나 READY 결제를 저장하고 커밋한다
        //    READY를 커밋한 뒤에 토스를 부르므로, 그 사이 들어온 탈퇴는 READY를 보고 거절된다
        Prepared prepared = newTransaction.execute(status -> prepare(contractId, memberId.get()));
        if (!prepared.needsCharge()) {
            return prepared.outcome();
        }

        // 2. 결제 (트랜잭션 밖, 잠금 없음). 토스 응답을 기다리는 동안 이 회원의 해지·카드 삭제를 막지 않는다
        ChargeResult result = charge(prepared);
        if (result.kind() == ChargeResult.Kind.UNKNOWN) {
            return Outcome.PENDING;
        }

        // 3. 반영 (트랜잭션 안, 다시 회원 잠금). 결제 중에 바뀌었을 수 있으므로 결제·계약을 다시 읽는다
        return newTransaction.execute(status ->
                apply(memberId.get(), contractId, prepared.paymentId(), result));
    }

    // 반영 단계
    // - 승인: 결제 APPROVED(카드 정보) → 이용 기간 1개월 추가 → 계약 회차 +1, 기간 연장
    //   결제 중에 해지됐어도(CANCEL_SCHEDULED) 연장한다. 결제는 이미 됐으므로 그 기간은 쓰고, 그다음에 끝난다
    // - 거절: 결제 FAILED → 계약 ENDED(PAYMENT_FAILED). 재시도·알림 없음, 카드는 남긴다
    // - 결제 안 함: 결제 FAILED(우리 코드) → 계약 ENDED(EXPIRED)
    // 결제가 이미 READY가 아니면 다른 실행이 먼저 반영한 것 → 건너뛴다
    private Outcome apply(Long memberId, Long contractId, Long paymentId, ChargeResult result) {
        paymentCustomerRepository.findByIdForUpdate(memberId)
                .orElseThrow(() -> new IllegalStateException("계약은 있는데 구매자 키가 없습니다. memberId=" + memberId));
        Payment payment = paymentRepository.findById(paymentId)
                .orElseThrow(() -> new IllegalStateException("갱신 결제가 없습니다. paymentId=" + paymentId));
        if (payment.getStatus() != PaymentStatus.READY) {
            return Outcome.SKIPPED;
        }
        AutoRenewal contract = autoRenewalRepository.findById(contractId)
                .orElseThrow(() -> new IllegalStateException("계약이 없습니다. contractId=" + contractId));
        OffsetDateTime now = OffsetDateTime.now(clock);

        return switch (result.kind()) {
            case APPROVED -> applyApproved(contract, payment, result.approved(), now);
            case DECLINED -> {
                payment.fail(result.failureCode(), result.failureMessage());
                endIfLive(contract, AutoRenewalEndType.PAYMENT_FAILED, now);
                log.info("갱신 결제 거절 → 계약 종료 memberId={} contractId={} orderId={} code={}",
                        memberId, contractId, payment.getOrderId(), result.failureCode());
                yield Outcome.PAYMENT_FAILED;
            }
            case NOT_CHARGED -> {
                payment.fail(NOT_CHARGED_CODE, "결제 전에 해지·이용 제한·판매 중지되어 결제하지 않음");
                endIfLive(contract, AutoRenewalEndType.EXPIRED, now);
                log.info("갱신 결제하지 않고 계약 종료 memberId={} contractId={} orderId={}",
                        memberId, contractId, payment.getOrderId());
                yield Outcome.EXPIRED;
            }
            case UNKNOWN -> throw new IllegalStateException("결과를 모르는 결제는 반영하지 않습니다.");
        };
    }

    // 승인 반영. 새 이용 기간은 지금 기간 끝부터 한 달 (기간 사이에 빈틈이 없고, 한국 시간 0시 기준이 유지된다)
    private Outcome applyApproved(AutoRenewal contract, Payment payment, ApprovedPayment approved, OffsetDateTime now) {
        OffsetDateTime paidAt = approved.approvedAt() != null ? approved.approvedAt() : now;
        payment.approve(approved.providerPaymentKey(), paidAt, contract.getId(),
                approved.cardCompany(), approved.cardMaskedNumber());

        OffsetDateTime periodStart = contract.getCurrentPeriodEnd();
        OffsetDateTime periodEnd = SubscriptionPeriods.oneMonthAfter(periodStart);
        subscriptionRepository.save(Subscription.paid(contract.getMemberId(), payment.getPlanCode(), payment.getId(),
                periodStart, periodEnd));

        if (contract.isLive()) {
            contract.extendTo(periodEnd);
        } else {
            // 갱신 결제가 READY인 동안 탈퇴는 거절되므로 생기면 안 된다. 결제·이용 기간은 기록하고 사람이 확인한다
            log.error("계약이 끝났는데 갱신 결제가 승인됨 memberId={} contractId={} orderId={} 종료방식={}",
                    contract.getMemberId(), contract.getId(), payment.getOrderId(), contract.getEndType());
        }
        log.info("자동 갱신 완료 memberId={} contractId={} orderId={} until={}",
                contract.getMemberId(), contract.getId(), payment.getOrderId(), periodEnd);
        return Outcome.RENEWED;
    }

    private static void endIfLive(AutoRenewal contract, AutoRenewalEndType type, OffsetDateTime now) {
        if (contract.isLive()) {
            contract.end(type, now);
        }
    }

    // 결제 단계. 예외는 결과로 바꿔 돌려준다 (토스가 결과를 알려 주지 않는 경우만 UNKNOWN)
    // 지난 실행에서 남은 READY면 먼저 주문번호로 조회한다
    //  - 기록 있음: 그 결과대로 (승인·거절·처리 중)
    //  - 기록 없음: 토스까지 가지 못한 요청 → 결제해도 되는 계약이면 같은 주문번호로 다시 결제 (토스 멱등키라 두 번 결제되지 않는다)
    //              해지 예약 등으로 이제 결제하면 안 되면 결제하지 않는다
    private ChargeResult charge(Prepared prepared) {
        BillingPaymentRequest request = prepared.request();
        if (prepared.confirmFirst()) {
            Optional<PaymentLookup> found;
            try {
                found = paymentGateway.findPaymentByOrderId(request.orderId());
            } catch (PaymentGatewayUnavailableException e) {
                log.warn("갱신 결제 조회 실패 (READY 유지) orderId={}", request.orderId());
                return ChargeResult.unknown();
            }
            if (found.isPresent()) {
                return fromLookup(found.get(), request);
            }
            if (!prepared.chargeAllowed()) {
                return ChargeResult.notCharged();
            }
            log.info("갱신 결제 기록 없음 → 같은 주문번호로 다시 결제 orderId={}", request.orderId());
        }

        try {
            return ChargeResult.approved(paymentGateway.payWithBillingKey(request));
        } catch (PaymentDeclinedException e) {
            return ChargeResult.declined(e.getProviderCode(), e.getProviderMessage());
        } catch (PaymentGatewayUnavailableException e) {
            log.warn("갱신 결제 결과 모름 (READY 유지) orderId={}", request.orderId());
            return ChargeResult.unknown();
        }
    }

    // 결제 조회 결과 → 결제 단계 결과
    // 승인 금액이 주문 금액과 다르면 자동으로 반영하지 않는다 (FR-SUB-04). READY로 남기고 오류 로그로 사람이 확인한다
    private ChargeResult fromLookup(PaymentLookup lookup, BillingPaymentRequest request) {
        return switch (lookup.status()) {
            case APPROVED -> {
                if (lookup.amount() != request.amount()) {
                    throw new IllegalStateException("갱신 결제 승인 금액이 주문 금액과 다릅니다. orderId="
                            + request.orderId() + " 주문=" + request.amount() + " 승인=" + lookup.amount());
                }
                yield ChargeResult.approved(new ApprovedPayment(lookup.providerPaymentKey(), lookup.approvedAt(),
                        lookup.cardCompany(), lookup.cardMaskedNumber()));
            }
            // 조회로는 거절 사유를 알 수 없어 조회 상태를 코드로 남긴다
            case FAILED -> ChargeResult.declined(LOOKUP_FAILED_CODE, "결제 조회 결과: 승인되지 않음");
            case CANCELED -> ChargeResult.declined(LOOKUP_CANCELED_CODE, "결제 조회 결과: 승인 후 취소됨");
            case IN_PROGRESS -> {
                log.info("갱신 결제 아직 처리 중 (READY 유지) orderId={}", request.orderId());
                yield ChargeResult.unknown();
            }
        };
    }

    // 준비 단계 (트랜잭션 안, 회원 잠금). 결제 없이 끝낼 계약은 여기서 끝낸다
    // 판단 순서:
    //  1. 다음 회차 결제가 READY로 남아 있음 → 결과 확인 (돈이 나갔을 수 있으므로 종료 판단보다 먼저)
    //  2. 해지 예약 → EXPIRED
    //  3. 이용 제한·탈퇴 회원 → EXPIRED (탈퇴 회원 계약은 탈퇴 때 이미 끝나므로 여기 오지 않는 게 정상)
    //  4. 판매 중지 플랜 → EXPIRED
    //  5. ACTIVE → 갱신 결제 READY 저장
    private Prepared prepare(Long contractId, Long memberId) {
        // 계약이 있으면 구매자 키도 있다 (구독 시작 때 만든다). 없으면 데이터가 잘못된 것
        PaymentCustomer customer = paymentCustomerRepository.findByIdForUpdate(memberId)
                .orElseThrow(() -> new IllegalStateException("계약은 있는데 구매자 키가 없습니다. memberId=" + memberId));

        OffsetDateTime now = OffsetDateTime.now(clock);
        AutoRenewal contract = autoRenewalRepository.findById(contractId).orElse(null);
        // 잠금을 기다리는 사이 탈퇴·다른 실행이 끝냈거나, 이미 연장됨
        if (contract == null || !contract.isLive() || contract.getCurrentPeriodEnd().isAfter(now)) {
            return Prepared.finished(Outcome.SKIPPED);
        }

        int nextPeriodNo = contract.getCurrentPeriodNo() + 1;
        Optional<Payment> nextPayment = paymentRepository.findActiveForPeriod(contract.getId(), nextPeriodNo);
        if (nextPayment.isPresent()) {
            if (nextPayment.get().getStatus() == PaymentStatus.APPROVED) {
                // 승인 반영과 기간 연장은 한 트랜잭션이라, 승인됐는데 연장 안 된 계약은 생기지 않아야 한다
                log.error("갱신 결제는 승인됐는데 기간이 연장되지 않음 contractId={} periodNo={}",
                        contract.getId(), nextPeriodNo);
                return Prepared.finished(Outcome.SKIPPED);
            }
            // READY: 지난 실행에서 결과를 몰랐던 결제 → 결과부터 확인
            Payment ready = nextPayment.get();
            boolean chargeAllowed = contract.getStatus() == AutoRenewalStatus.ACTIVE
                    && memberAccessChecker.isUsable(memberId)
                    && planRepository.findById(contract.getPlanCode()).map(Plan::isActive).orElse(false);
            return Prepared.confirm(ready.getId(), toRequest(contract, customer, ready), chargeAllowed);
        }

        if (contract.getStatus() == AutoRenewalStatus.CANCEL_SCHEDULED) {
            return Prepared.finished(endWithoutPayment(contract, now, "해지 예약 만료"));
        }
        if (!memberAccessChecker.isUsable(memberId)) {
            return Prepared.finished(endWithoutPayment(contract, now, "이용 제한 회원"));
        }
        Plan plan = planRepository.findById(contract.getPlanCode()).orElse(null);
        if (plan == null || !plan.isActive()) {
            // 플랜 행이 없으면(데이터 오류) 판매 중지로 보고 결제하지 않는다
            return Prepared.finished(endWithoutPayment(contract, now, "판매 중지 플랜"));
        }

        return saveRenewalPayment(contract, customer, plan, nextPeriodNo, now);
    }

    // 결제 없이 계약을 끝낸다. 이미 결제한 이용 기간은 그대로라, 기간이 끝났으니 바로 FREE로 보인다
    private Outcome endWithoutPayment(AutoRenewal contract, OffsetDateTime now, String reason) {
        contract.end(AutoRenewalEndType.EXPIRED, now);
        log.info("자동 갱신 없이 계약 종료 memberId={} contractId={} 사유={} 기간끝={}",
                contract.getMemberId(), contract.getId(), reason, contract.getCurrentPeriodEnd());
        return Outcome.EXPIRED;
    }

    // 다음 회차 갱신 결제를 READY로 저장하고, 토스에 보낼 결제 요청을 만든다
    // - 금액: 지금 플랜 가격 (가격이 바뀌었으면 바뀐 가격으로 갱신)
    // - 주문번호: 첫 결제와 같은 무작위 규칙. 결과를 모르면 다음 실행 때 이 번호로 조회·재결제한다
    // - 같은 계약·회차의 READY·APPROVED는 DB 부분 UNIQUE로 하나만 생긴다 (회원 잠금 안이라 보통은 겹치지 않는다)
    private Prepared saveRenewalPayment(AutoRenewal contract, PaymentCustomer customer, Plan plan,
                                        int periodNo, OffsetDateTime now) {
        Payment payment = paymentRepository.save(Payment.renewal(contract.getMemberId(),
                PaymentOrderService.newOrderId(clock), paymentGateway.providerName(), plan.getCode(),
                plan.getMonthlyPrice(), contract.getId(), periodNo, now));
        log.info("갱신 결제 준비 memberId={} contractId={} periodNo={} orderId={} amount={}",
                contract.getMemberId(), contract.getId(), periodNo, payment.getOrderId(), payment.getAmount());

        return Prepared.charge(payment.getId(), toRequest(contract, customer, payment));
    }

    // 결제(READY)를 토스에 보낼 결제 요청으로. 금액·주문번호는 READY에 저장한 값 그대로 쓴다
    // 상품명은 판매 여부와 상관없이 플랜에서 읽는다 (READY를 만든 뒤 판매가 중지돼도 그 결제는 확인해야 한다)
    private BillingPaymentRequest toRequest(AutoRenewal contract, PaymentCustomer customer, Payment payment) {
        // 살아 있는 계약의 카드는 지울 수 없다 (CARD-2의 CARD_IN_USE, DB 제약). 없으면 데이터가 잘못된 것
        BillingKey card = billingKeyRepository.findById(contract.getBillingKeyId())
                .orElseThrow(() -> new IllegalStateException("계약의 카드가 없습니다. contractId=" + contract.getId()));
        Plan plan = planRepository.findById(payment.getPlanCode())
                .orElseThrow(() -> new IllegalStateException("결제의 플랜이 없습니다. plan=" + payment.getPlanCode()));
        return new BillingPaymentRequest(card.getBillingKey(), customer.getCustomerKey(), payment.getOrderId(),
                PaymentOrderService.orderName(plan), payment.getAmount());
    }
}
