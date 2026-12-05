package com.peachfive.peachtalk.subscription.service;

import com.peachfive.peachtalk.subscription.entity.Payment;
import com.peachfive.peachtalk.subscription.entity.PaymentRefund;
import com.peachfive.peachtalk.subscription.entity.PaymentRefundStatus;
import com.peachfive.peachtalk.subscription.repository.PaymentRefundRepository;
import com.peachfive.peachtalk.subscription.repository.PaymentRepository;
import java.time.Clock;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

// 처리 중으로 남은 환불 복구 (S15P31C109-386). RefundRecoveryScheduler가 주기마다 부르고, 테스트는 process를 직접 부른다
//
// 즉시 해지(SUB-6)에서 토스 부분 취소의 응답을 받지 못하면 환불은 REQUESTED로 남는다 (토스에서는 처리됐을 수도 있다)
// 요청 후 min-age가 지난 REQUESTED를 같은 멱등키로 다시 요청해 결과를 맞춘다 (PaymentRefundProcessor, 즉시 해지와 같은 코드)
// - 토스 성공 → DONE (처음 요청이 이미 처리됐으면 토스가 같은 결과를 돌려준다 → 두 번 환불되지 않는다)
// - 토스 거절 → FAILED (관리자 확인)
// - 또 응답 없음 → REQUESTED 그대로, 다음 실행 때 다시 요청
// - 요청 후 give-up-after(기본 14일)가 지남 → 토스를 부르지 않고 FAILED(REFUND_UNCONFIRMED)
//   토스 멱등키는 15일 동안만 유효하다. 그 뒤에 같은 키로 보내면 새 요청으로 처리돼 두 번 환불될 수 있어서 그 전에 멈춘다
// min-age: 즉시 해지 요청이 아직 토스 응답을 기다리는 중(최대 60초)일 수 있어서 바로 건드리지 않는다
@Service
public class RefundRecoveryService {

    private static final Logger log = LoggerFactory.getLogger(RefundRecoveryService.class);

    // 오래 확인하지 못해 포기한 환불의 failure_code (토스 거절 코드와 구분)
    public static final String UNCONFIRMED_CODE = "REFUND_UNCONFIRMED";
    static final String UNCONFIRMED_MESSAGE = "토스 환불 결과를 확인하지 못해 자동 재시도를 멈춤 (관리자 확인 필요)";
    // 토스 멱등키 유효기간. give-up-after는 이보다 짧아야 한다 (설정이 잘못되면 앱이 시작하지 않는다)
    static final Duration IDEMPOTENCY_KEY_VALIDITY = Duration.ofDays(15);

    // 환불 한 건을 처리한 결과 (실행 로그의 건수 집계용)
    public enum Outcome {
        DONE,       // 토스 환불 완료 → DONE
        FAILED,     // 토스가 거절 → FAILED
        GAVE_UP,    // give-up-after가 지나도록 확인 못 함 → FAILED(REFUND_UNCONFIRMED)
        PENDING,    // 또 응답 없음 → REQUESTED 유지, 다음 실행 때 다시 요청
        SKIPPED     // 처리할 것 없음 (이미 반영됨, 요청 후 min-age가 안 지남)
    }

    private final PaymentRefundRepository paymentRefundRepository;
    private final PaymentRepository paymentRepository;
    private final PaymentRefundProcessor paymentRefundProcessor;
    private final Clock clock;
    private final Duration minAge;
    private final Duration giveUpAfter;
    private final int batchSize;
    // 포기 기록은 부른 쪽과 상관없이 따로 커밋한다
    private final TransactionTemplate newTransaction;

    public RefundRecoveryService(PaymentRefundRepository paymentRefundRepository,
                                 PaymentRepository paymentRepository,
                                 PaymentRefundProcessor paymentRefundProcessor,
                                 Clock clock,
                                 PlatformTransactionManager transactionManager,
                                 @Value("${peachtalk.refund-recovery.min-age}") Duration minAge,
                                 @Value("${peachtalk.refund-recovery.give-up-after}") Duration giveUpAfter,
                                 @Value("${peachtalk.refund-recovery.batch-size}") int batchSize) {
        if (!giveUpAfter.minus(minAge).isPositive()) {
            throw new IllegalArgumentException("give-up-after는 min-age보다 길어야 합니다.");
        }
        if (giveUpAfter.compareTo(IDEMPOTENCY_KEY_VALIDITY) >= 0) {
            throw new IllegalArgumentException("give-up-after는 토스 멱등키 유효기간(15일)보다 짧아야 합니다.");
        }
        if (batchSize <= 0) {
            throw new IllegalArgumentException("batch-size는 1 이상이어야 합니다.");
        }
        this.paymentRefundRepository = paymentRefundRepository;
        this.paymentRepository = paymentRepository;
        this.paymentRefundProcessor = paymentRefundProcessor;
        this.clock = clock;
        this.minAge = minAge;
        this.giveUpAfter = giveUpAfter;
        this.batchSize = batchSize;
        this.newTransaction = new TransactionTemplate(transactionManager);
        this.newTransaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    // 복구 대상을 오래된 순으로 batch-size건까지 처리하고 결과별 건수를 돌려준다. 남은 건은 다음 실행에서 처리한다
    // 한 건이 예상 못 한 오류로 실패해도 로그만 남기고 다음 건을 처리한다 (실패한 건은 REQUESTED라 다음 실행 때 다시 대상이 된다)
    // 로컬 DB의 모든 REQUESTED를 건드리므로 테스트에서는 부르지 않는다
    public Map<Outcome, Integer> recoverStaleRefunds() {
        OffsetDateTime now = OffsetDateTime.now(clock);
        List<Long> ids = paymentRefundRepository.findStaleRequestedIds(now.minus(minAge), PageRequest.of(0, batchSize));
        Map<Outcome, Integer> counts = new EnumMap<>(Outcome.class);
        if (ids.isEmpty()) {
            return counts;
        }

        int errors = 0;
        for (Long refundId : ids) {
            try {
                counts.merge(process(refundId), 1, Integer::sum);
            } catch (RuntimeException e) {
                errors++;
                log.warn("환불 복구 실패 refundId={}", refundId, e);
            }
        }
        log.info("환불 복구 실행 대상={} 결과={} 오류={}", ids.size(), counts, errors);
        return counts;
    }

    // 환불 한 건 처리. 트랜잭션 안에서 부르지 않는다 (토스를 부르는 동안 DB 연결을 쥐지 않도록)
    // 여기서는 잠그지 않고 읽어 판단만 한다. 반영·포기는 환불 행을 잠그고 아직 REQUESTED인지 다시 확인한 뒤 한다
    public Outcome process(Long refundId) {
        Optional<PaymentRefund> found = paymentRefundRepository.findById(refundId);
        if (found.isEmpty() || !found.get().isRequested()) {
            return Outcome.SKIPPED;
        }
        PaymentRefund refund = found.get();
        OffsetDateTime now = OffsetDateTime.now(clock);
        if (refund.getRequestedAt().isAfter(now.minus(minAge))) {
            return Outcome.SKIPPED;
        }
        if (!refund.getRequestedAt().isAfter(now.minus(giveUpAfter))) {
            return giveUp(refundId);
        }

        // 환불 기록은 승인된 결제에만 생긴다 (즉시 해지 1단계에서 확인). 결제 키가 없으면 데이터가 깨진 것이다
        Payment payment = paymentRepository.findById(refund.getPaymentId())
                .filter(p -> p.getProviderPaymentKey() != null)
                .orElseThrow(() -> new IllegalStateException(
                        "환불할 결제의 결제 키가 없습니다. refundId=" + refundId + ", paymentId=" + refund.getPaymentId()));
        PaymentRefundStatus status = paymentRefundProcessor.process(new PaymentRefundProcessor.Target(
                refund.getId(), refund.getAmount(), payment.getProviderPaymentKey(), refund.getIdempotencyKey()));
        return switch (status) {
            case DONE -> Outcome.DONE;
            case FAILED -> Outcome.FAILED;
            case REQUESTED -> {
                log.warn("환불 결과 아직 모름 (REQUESTED 유지) refundId={} 요청={}", refundId, refund.getRequestedAt());
                yield Outcome.PENDING;
            }
        };
    }

    // 확인을 포기한다. 잠근 뒤 아직 REQUESTED일 때만 (그 사이 다른 쪽이 반영했으면 SKIPPED)
    private Outcome giveUp(Long refundId) {
        return newTransaction.execute(status -> {
            PaymentRefund refund = paymentRefundRepository.findByIdForUpdate(refundId).orElse(null);
            if (refund == null || !refund.isRequested()) {
                return Outcome.SKIPPED;
            }
            refund.fail(UNCONFIRMED_CODE, UNCONFIRMED_MESSAGE, OffsetDateTime.now(clock));
            log.error("환불 결과를 오래 확인하지 못해 재시도 중단(관리자 확인 필요) refundId={} memberId={} 환불액={} 요청={}",
                    refund.getId(), refund.getMemberId(), refund.getAmount(), refund.getRequestedAt());
            return Outcome.GAVE_UP;
        });
    }
}
