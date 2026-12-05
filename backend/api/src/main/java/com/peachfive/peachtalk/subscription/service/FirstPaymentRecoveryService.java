package com.peachfive.peachtalk.subscription.service;

import com.peachfive.peachtalk.common.security.MemberAccessChecker;
import com.peachfive.peachtalk.subscription.dto.PaymentLookup;
import com.peachfive.peachtalk.subscription.entity.AutoRenewal;
import com.peachfive.peachtalk.subscription.entity.BillingKey;
import com.peachfive.peachtalk.subscription.entity.Payment;
import com.peachfive.peachtalk.subscription.entity.PaymentStatus;
import com.peachfive.peachtalk.subscription.entity.Subscription;
import com.peachfive.peachtalk.subscription.exception.PaymentCancelRejectedException;
import com.peachfive.peachtalk.subscription.exception.PaymentGatewayUnavailableException;
import com.peachfive.peachtalk.subscription.repository.AutoRenewalRepository;
import com.peachfive.peachtalk.subscription.repository.BillingKeyRepository;
import com.peachfive.peachtalk.subscription.repository.PaymentCustomerRepository;
import com.peachfive.peachtalk.subscription.repository.PaymentRepository;
import com.peachfive.peachtalk.subscription.repository.SubscriptionRepository;
import java.time.Clock;
import java.time.Duration;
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

// 첫 결제 결과 복구 (S15P31C109-233). FirstPaymentRecoveryScheduler가 주기마다 부르고, 테스트는 직접 부른다
//
// 첫 결제 주문은 주문(PAY-1) 때 READY로 생긴다. 그래서 READY 첫 결제에는 두 가지가 섞여 있고 DB만으로는 구분할 수 없다
// - 대부분: 카드 등록창을 닫아 결제를 시도하지 않은 주문
// - 드물게: 구독 시작(SUB-4)에서 토스 통신 실패(502)나 승인 직후 서버 저장 실패로 결과를 모르는 주문
// 그래서 주문 후 RECOVERY_DELAY가 지난 READY 첫 결제를 모두 토스 주문번호로 조회해 맞춘다
// - 토스에 기록 없음·승인 안 됨 → FAILED
// - 토스에서 승인됨 → 계약·이용 기간 생성 (구독 시작과 같은 결과)
// - 토스에서 승인됐지만 이미 다른 주문으로 구독 중이거나, 탈퇴·이용 제한 회원 → 취소 대상 (토스 결제 취소)
// - 조회 실패·처리 중 → READY 그대로, 다음 실행 때 다시 조회
//
// 자동 갱신(SubscriptionRenewalService)과 같은 방식으로 처리한다. 토스 호출은 항상 트랜잭션·잠금 밖에서 한다
//  1. 회원 잠금 → 결제를 다시 읽어 아직 READY인지 확인
//  2. 잠금 없이 토스 조회 (응답을 기다리는 동안 이 회원의 다른 요청을 막지 않는다)
//  3. 다시 회원 잠금 → 결제를 다시 읽고 반영. 취소 대상이면 아무것도 바꾸지 않고 취소할 내용만 돌려준다
//  4. (취소 대상만) 잠금 없이 토스 결제 취소
//  5. (취소 대상만) 다시 회원 잠금 → CANCELED 기록
// 취소 응답을 못 받으면 READY로 남고, 다음 실행의 조회에서 토스가 이미 취소했으면 그때 CANCELED로 기록한다
//
// 여기의 결제 취소(전액)는 사용자 환불이 아니다. 늦게 확인한 결제를 쓸 수 없는 경우에만 시스템이 되돌린다
// 사용자가 요청하는 환불은 즉시 해지의 부분 취소뿐이다 (SubscriptionTerminateService, S15P31C109-385)
@Service
public class FirstPaymentRecoveryService {

    private static final Logger log = LoggerFactory.getLogger(FirstPaymentRecoveryService.class);

    // 주문 후 이만큼 지난 READY만 복구한다 = 주문 유효 시간(30분) + 여유
    // 유효 시간 직전에 시작한 구독 시작(SUB-4)이 토스 응답(최대 60초)을 기다리는 중일 수 있어서 바로 건드리지 않는다
    static final Duration RECOVERY_DELAY = SubscriptionStartService.ORDER_VALIDITY.plus(Duration.ofMinutes(10));
    // 이보다 오래 결과를 모르면 경고 로그 (토스 장애가 길거나, 조회해도 계속 처리 중)
    static final Duration STALE_WARNING = Duration.ofHours(2);

    // payments.failure_code에 남기는 값 (토스 거절 코드와 구분)
    static final String NOT_PAID_CODE = "FIRST_PAYMENT_NOT_PAID";   // 토스에 결제 기록 없음 (결제를 시도하지 않은 주문)
    static final String LOOKUP_FAILED_CODE = "LOOKUP_FAILED";       // 토스 조회 결과 승인 안 됨
    static final String LOOKUP_CANCELED_CODE = "LOOKUP_CANCELED";   // 토스 조회 결과 이미 취소됨 (취소한 이유를 모름)

    // 토스 승인 결제를 시스템이 취소하는 이유. failure_code에 남기고 토스 취소 사유(cancelReason)로도 보낸다
    enum CancelReason {
        DUPLICATE("DUPLICATE_CANCELED", "중복 결제 자동 취소"),                          // 다른 주문으로 이미 구독 중
        UNUSABLE_MEMBER("UNUSABLE_MEMBER_CANCELED", "결제 확인 전 탈퇴·이용 제한 회원 결제 자동 취소");

        final String code;
        final String message;

        CancelReason(String code, String message) {
            this.code = code;
            this.message = message;
        }
    }

    // 결제 한 건을 처리한 결과 (실행 로그의 건수 집계용)
    public enum Outcome {
        RECOVERED,                 // 토스 승인 → 저장 카드로 계약·이용 기간 생성 (자동 갱신)
        RECOVERED_WITHOUT_CARD,    // 토스 승인 → 카드를 몰라 해지 예약 계약으로 생성 (1개월만, 갱신 없음)
        FAILED,                    // 토스에 기록 없음·승인 안 됨 → FAILED
        CANCELED,                  // 토스 결제 취소 완료(이번에 취소했거나 이미 취소됨) → CANCELED
        CANCEL_REJECTED,           // 토스가 취소를 거절 → READY 유지, 오류 로그로 사람이 확인
        PENDING,                   // 조회·취소 결과 모름, 처리 중 → READY 유지, 다음 실행 때 다시 조회
        SKIPPED                    // 처리할 것 없음 (이미 반영됨, 주문 후 RECOVERY_DELAY가 안 지남)
    }

    // 반영 단계 결과: 끝났으면 outcome, 토스 취소가 필요하면 취소할 결제와 이유
    private record Applied(Outcome outcome, PaymentLookup toCancel, CancelReason reason, String orderId) {

        static Applied finished(Outcome outcome) {
            return new Applied(outcome, null, null, null);
        }

        static Applied cancel(PaymentLookup approved, CancelReason reason, String orderId) {
            return new Applied(null, approved, reason, orderId);
        }

        boolean needsCancel() {
            return toCancel != null;
        }
    }

    private final PaymentRepository paymentRepository;
    private final PaymentCustomerRepository paymentCustomerRepository;
    private final AutoRenewalRepository autoRenewalRepository;
    private final BillingKeyRepository billingKeyRepository;
    private final SubscriptionRepository subscriptionRepository;
    private final PaymentGateway paymentGateway;
    private final MemberAccessChecker memberAccessChecker;
    private final Clock clock;
    // 결제마다 각자의 트랜잭션. 누가 불러도 따로 커밋되도록 항상 새로 연다 (자동 갱신과 같음)
    private final TransactionTemplate newTransaction;

    public FirstPaymentRecoveryService(PaymentRepository paymentRepository,
                                       PaymentCustomerRepository paymentCustomerRepository,
                                       AutoRenewalRepository autoRenewalRepository,
                                       BillingKeyRepository billingKeyRepository,
                                       SubscriptionRepository subscriptionRepository,
                                       PaymentGateway paymentGateway,
                                       MemberAccessChecker memberAccessChecker,
                                       Clock clock,
                                       PlatformTransactionManager transactionManager) {
        this.paymentRepository = paymentRepository;
        this.paymentCustomerRepository = paymentCustomerRepository;
        this.autoRenewalRepository = autoRenewalRepository;
        this.billingKeyRepository = billingKeyRepository;
        this.subscriptionRepository = subscriptionRepository;
        this.paymentGateway = paymentGateway;
        this.memberAccessChecker = memberAccessChecker;
        this.clock = clock;
        this.newTransaction = new TransactionTemplate(transactionManager);
        this.newTransaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    // 복구 대상을 모두 처리하고 결과별 건수를 돌려준다
    // 한 건이 예상 못 한 오류로 실패해도 로그만 남기고 다음 건을 처리한다 (실패한 건은 READY라 다음 실행 때 다시 대상이 된다)
    public Map<Outcome, Integer> recoverStalePayments() {
        List<Long> ids = paymentRepository.findStaleFirstPaymentIds(cutoff());
        Map<Outcome, Integer> counts = new EnumMap<>(Outcome.class);
        if (ids.isEmpty()) {
            return counts;
        }

        int errors = 0;
        for (Long paymentId : ids) {
            try {
                counts.merge(process(paymentId), 1, Integer::sum);
            } catch (RuntimeException e) {
                errors++;
                log.warn("첫 결제 복구 실패 paymentId={}", paymentId, e);
            }
        }
        log.info("첫 결제 복구 실행 대상={} 결과={} 오류={}", ids.size(), counts, errors);
        return counts;
    }

    // 결제 한 건 처리. READY 첫 결제가 아니거나 아직 RECOVERY_DELAY가 안 지났으면 아무것도 하지 않는다 (SKIPPED)
    // 잠글 회원 ID를 먼저 알아야 하므로 결제를 한 번 읽고, 잠근 뒤 새 트랜잭션에서 다시 읽어 판단한다
    // 테스트는 다른 결제를 건드리지 않도록 recoverStalePayments 대신 이 메서드를 직접 부른다
    public Outcome process(Long paymentId) {
        Optional<Payment> found = paymentRepository.findById(paymentId);
        if (found.isEmpty() || !isRecoveryTarget(found.get())) {
            return Outcome.SKIPPED;
        }
        Long memberId = found.get().getMemberId();

        // 1. 확인 (트랜잭션 안, 회원 잠금): 잠금을 기다리는 사이 다른 실행이 반영했을 수 있다
        String orderId = newTransaction.execute(status -> {
            lockMember(memberId);
            return paymentRepository.findById(paymentId)
                    .filter(this::isRecoveryTarget)
                    .map(Payment::getOrderId)
                    .orElse(null);
        });
        if (orderId == null) {
            return Outcome.SKIPPED;
        }

        // 2. 토스 조회 (트랜잭션 밖, 잠금 없음)
        Optional<PaymentLookup> lookup;
        try {
            lookup = paymentGateway.findPaymentByOrderId(orderId);
        } catch (PaymentGatewayUnavailableException e) {
            warnIfStale(found.get(), "토스 조회 실패");
            return Outcome.PENDING;
        }

        // 3. 반영 (트랜잭션 안, 다시 회원 잠금)
        Applied applied = newTransaction.execute(status -> apply(memberId, paymentId, lookup));
        if (!applied.needsCancel()) {
            return applied.outcome();
        }

        // 4. 토스 결제 취소 (트랜잭션 밖, 잠금 없음)
        PaymentLookup approved = applied.toCancel();
        CancelReason reason = applied.reason();
        try {
            paymentGateway.cancelPayment(approved.providerPaymentKey(), applied.orderId(), reason.message);
        } catch (PaymentGatewayUnavailableException e) {
            // 취소됐는지 모른다. 다음 실행의 조회에서 확인한다 (취소됐으면 CANCELED, 아니면 다시 취소)
            log.warn("첫 결제 취소 결과 모름 (READY 유지) memberId={} orderId={}", memberId, applied.orderId());
            return Outcome.PENDING;
        } catch (PaymentCancelRejectedException e) {
            // 토스 연결부가 이미 ERROR 로그를 남겼다. 돈이 나간 채로 남으므로 사람이 확인한다
            log.error("첫 결제 취소 거절 (READY 유지, 사람 확인 필요) memberId={} orderId={} 이유={} code={}",
                    memberId, applied.orderId(), reason.code, e.getProviderCode());
            return Outcome.CANCEL_REJECTED;
        }

        // 5. CANCELED 기록 (트랜잭션 안, 다시 회원 잠금)
        return newTransaction.execute(status -> recordCanceled(memberId, paymentId, approved, reason));
    }

    // 반영 단계. 결제가 이미 READY가 아니면 다른 실행이 먼저 반영한 것 → 건너뛴다
    private Applied apply(Long memberId, Long paymentId, Optional<PaymentLookup> lookup) {
        lockMember(memberId);
        Payment payment = paymentRepository.findById(paymentId)
                .orElseThrow(() -> new IllegalStateException("첫 결제가 없습니다. paymentId=" + paymentId));
        if (payment.getStatus() != PaymentStatus.READY) {
            return Applied.finished(Outcome.SKIPPED);
        }

        if (lookup.isEmpty()) {
            payment.fail(NOT_PAID_CODE, "토스에 결제 기록 없음 (결제하지 않은 주문)");
            log.debug("결제하지 않은 첫 결제 주문 정리 memberId={} orderId={}", memberId, payment.getOrderId());
            return Applied.finished(Outcome.FAILED);
        }

        PaymentLookup result = lookup.get();
        return switch (result.status()) {
            case FAILED -> {
                payment.fail(LOOKUP_FAILED_CODE, "결제 조회 결과: 승인되지 않음");
                log.info("첫 결제 조회 결과 승인 안 됨 → FAILED memberId={} orderId={}", memberId, payment.getOrderId());
                yield Applied.finished(Outcome.FAILED);
            }
            case CANCELED -> {
                // 지난 실행에서 취소했는데 응답을 못 받은 경우가 대부분이다. 지금도 취소할 이유가 보이면 그 이유로 남긴다
                Optional<CancelReason> reason = cancelReason(memberId);
                payment.cancel(result.providerPaymentKey(), result.approvedAt(), result.cardCompany(),
                        result.cardMaskedNumber(),
                        reason.map(r -> r.code).orElse(LOOKUP_CANCELED_CODE),
                        reason.map(r -> r.message).orElse("결제 조회 결과: 이미 취소됨"));
                log.info("첫 결제 조회 결과 이미 취소됨 → CANCELED memberId={} orderId={}", memberId, payment.getOrderId());
                yield Applied.finished(Outcome.CANCELED);
            }
            case IN_PROGRESS -> {
                warnIfStale(payment, "토스에서 아직 처리 중");
                yield Applied.finished(Outcome.PENDING);
            }
            case APPROVED -> applyApproved(memberId, payment, result);
        };
    }

    // 취소 기록 단계. 취소하는 동안 다른 실행이 먼저 기록했으면 건너뛴다
    private Outcome recordCanceled(Long memberId, Long paymentId, PaymentLookup approved, CancelReason reason) {
        lockMember(memberId);
        Payment payment = paymentRepository.findById(paymentId)
                .orElseThrow(() -> new IllegalStateException("첫 결제가 없습니다. paymentId=" + paymentId));
        if (payment.getStatus() != PaymentStatus.READY) {
            return Outcome.SKIPPED;
        }
        payment.cancel(approved.providerPaymentKey(), approved.approvedAt(), approved.cardCompany(),
                approved.cardMaskedNumber(), reason.code, reason.message);
        log.info("첫 결제 자동 취소 완료 memberId={} orderId={} 이유={}", memberId, payment.getOrderId(), reason.code);
        return Outcome.CANCELED;
    }

    // 토스 승인 반영
    // - 승인 금액이 주문 금액과 다르면 자동으로 반영하지 않는다 (FR-SUB-04). READY로 남고 오류 로그로 사람이 확인한다
    // - 이용 제한·탈퇴 회원이거나 이미 살아 있는 계약이 있으면(다른 주문으로 구독) 계약을 만들지 않고 취소한다
    // - 그 밖에는 구독 시작(SUB-4)과 같은 결과: 계약 → 결제 승인 기록 → 이용 기간 (결제한 한국 날짜 0시부터 한 달)
    private Applied applyApproved(Long memberId, Payment payment, PaymentLookup approved) {
        if (approved.amount() != payment.getAmount()) {
            throw new IllegalStateException("첫 결제 승인 금액이 주문 금액과 다릅니다. orderId="
                    + payment.getOrderId() + " 주문=" + payment.getAmount() + " 승인=" + approved.amount());
        }
        Optional<CancelReason> reason = cancelReason(memberId);
        if (reason.isPresent()) {
            log.warn("토스 승인됐지만 쓸 수 없는 결제 → 취소 memberId={} orderId={} 이유={}",
                    memberId, payment.getOrderId(), reason.get().code);
            return Applied.cancel(approved, reason.get(), payment.getOrderId());
        }

        OffsetDateTime now = OffsetDateTime.now(clock);
        OffsetDateTime paidAt = approved.approvedAt() != null ? approved.approvedAt() : now;
        OffsetDateTime periodStart = SubscriptionPeriods.startOfPaidDay(paidAt);
        OffsetDateTime periodEnd = SubscriptionPeriods.oneMonthAfter(periodStart);

        Optional<BillingKey> card = findUsedCard(memberId, approved);
        AutoRenewal contract = autoRenewalRepository.save(card
                .map(c -> AutoRenewal.start(memberId, payment.getPlanCode(), c.getId(), periodStart, periodEnd))
                .orElseGet(() -> AutoRenewal.startCanceledWithoutCard(memberId, payment.getPlanCode(),
                        periodStart, periodEnd, now)));
        payment.approve(approved.providerPaymentKey(), paidAt, contract.getId(),
                approved.cardCompany(), approved.cardMaskedNumber());
        subscriptionRepository.save(
                Subscription.paid(memberId, payment.getPlanCode(), payment.getId(), periodStart, periodEnd));

        if (!periodEnd.isAfter(now)) {
            // 토스 장애 등으로 한 달 넘게 복구하지 못한 경우. 이용 기간이 이미 끝났다 (자동 갱신이 다음 실행 때 처리)
            log.warn("복구한 첫 결제의 이용 기간이 이미 끝남 memberId={} orderId={} until={}",
                    memberId, payment.getOrderId(), periodEnd);
        }
        if (card.isPresent()) {
            log.info("첫 결제 복구 → 구독 시작 memberId={} orderId={} plan={} until={}",
                    memberId, payment.getOrderId(), payment.getPlanCode(), periodEnd);
            return Applied.finished(Outcome.RECOVERED);
        }
        log.warn("첫 결제 복구 → 결제 카드를 몰라 해지 예약 계약으로 시작 memberId={} orderId={} plan={} until={}",
                memberId, payment.getOrderId(), payment.getPlanCode(), periodEnd);
        return Applied.finished(Outcome.RECOVERED_WITHOUT_CARD);
    }

    // 승인된 첫 결제를 쓸 수 없는 이유 (회원 잠금 안에서 부른다)
    // - 탈퇴·이용 제한 회원: 결제가 확인되기 전에 탈퇴했거나 이용 제한됐다
    // - 이미 살아 있는 계약: 결과를 모르는 사이 다른 주문으로 다시 구독했다 (이중 결제)
    private Optional<CancelReason> cancelReason(Long memberId) {
        if (!memberAccessChecker.isUsable(memberId)) {
            return Optional.of(CancelReason.UNUSABLE_MEMBER);
        }
        Optional<AutoRenewal> live = autoRenewalRepository.findLiveByMemberId(memberId);
        if (live.isPresent()) {
            log.error("첫 결제 이중 결제 발견 memberId={} 이미 구독 중인 contractId={}", memberId, live.get().getId());
            return Optional.of(CancelReason.DUPLICATE);
        }
        return Optional.empty();
    }

    // 결제에 쓴 카드 찾기: 토스 조회의 카드사·마스킹 번호가 같은 회원 카드가 딱 하나일 때만
    // 주문에는 카드 ID가 없고, 새 카드로 결제했으면 카드 행이 롤백돼 없을 수 있다
    // 같은 카드사·번호가 여러 장이면(같은 카드를 다시 등록) 어느 빌링키인지 몰라 찾지 못한 것으로 본다
    private Optional<BillingKey> findUsedCard(Long memberId, PaymentLookup approved) {
        if (approved.cardCompany() == null || approved.cardMaskedNumber() == null) {
            return Optional.empty();
        }
        List<BillingKey> matches = billingKeyRepository.findAllByMemberIdOrderByIdDesc(memberId).stream()
                .filter(card -> approved.cardCompany().equals(card.getCardCompany())
                        && approved.cardMaskedNumber().equals(card.getCardMaskedNumber()))
                .toList();
        return matches.size() == 1 ? Optional.of(matches.get(0)) : Optional.empty();
    }

    // 복구 대상: READY 첫 결제이고 주문 후 RECOVERY_DELAY가 지남
    private boolean isRecoveryTarget(Payment payment) {
        return payment.getStatus() == PaymentStatus.READY
                && payment.isFirstPayment()
                && payment.getCreatedAt().isBefore(cutoff());
    }

    private OffsetDateTime cutoff() {
        return OffsetDateTime.now(clock).minus(RECOVERY_DELAY);
    }

    // 첫 결제 주문이 있으면 구매자 키도 있다 (주문 때 만든다). 없으면 데이터가 잘못된 것
    private void lockMember(Long memberId) {
        paymentCustomerRepository.findByIdForUpdate(memberId)
                .orElseThrow(() -> new IllegalStateException("첫 결제 주문은 있는데 구매자 키가 없습니다. memberId=" + memberId));
    }

    private void warnIfStale(Payment payment, String reason) {
        if (payment.getCreatedAt().isBefore(OffsetDateTime.now(clock).minus(STALE_WARNING))) {
            log.warn("첫 결제 결과를 오래 확인하지 못함 (READY 유지) memberId={} orderId={} 주문={} 사유={}",
                    payment.getMemberId(), payment.getOrderId(), payment.getCreatedAt(), reason);
        } else {
            log.info("첫 결제 결과 확인 보류 (READY 유지) orderId={} 사유={}", payment.getOrderId(), reason);
        }
    }
}
