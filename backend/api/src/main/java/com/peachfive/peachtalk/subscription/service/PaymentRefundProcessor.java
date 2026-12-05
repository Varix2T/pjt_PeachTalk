package com.peachfive.peachtalk.subscription.service;

import com.peachfive.peachtalk.subscription.dto.PartialCancelRequest;
import com.peachfive.peachtalk.subscription.dto.PartialCancelResult;
import com.peachfive.peachtalk.subscription.entity.PaymentRefund;
import com.peachfive.peachtalk.subscription.entity.PaymentRefundStatus;
import com.peachfive.peachtalk.subscription.exception.PaymentCancelRejectedException;
import com.peachfive.peachtalk.subscription.exception.PaymentGatewayUnavailableException;
import com.peachfive.peachtalk.subscription.repository.PaymentRefundRepository;
import java.time.Clock;
import java.time.OffsetDateTime;
import java.util.Objects;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

// 환불 기록(REQUESTED) 하나를 토스 부분 취소로 처리하고 결과를 반영한다 (S15P31C109-385·386)
// 즉시 해지(SubscriptionTerminateService)와 환불 복구(RefundRecoveryService)가 같이 쓴다
//  1. 토스 부분 취소 (트랜잭션 밖, 잠금 없음). 환불 기록의 멱등키를 그대로 보낸다
//     → 같은 환불을 몇 번 다시 요청해도 토스에서는 한 번만 취소된다 (멱등키 유효기간 15일)
//  2. 반영 (새 트랜잭션, 환불 행 잠금): 완료 DONE / 거절 FAILED / 결과 모름은 REQUESTED 그대로
//     잠근 뒤 아직 REQUESTED일 때만 바꾼다 → 즉시 해지 응답과 복구가 동시에 반영해도 한 번만 바뀐다
// 토스 쪽 결과는 예외로 던지지 않고 처리 뒤 상태로 돌려준다
@Component
public class PaymentRefundProcessor {

    private static final Logger log = LoggerFactory.getLogger(PaymentRefundProcessor.class);

    static final String REFUND_REASON = "즉시 해지 남은 기간 환불";

    private final PaymentRefundRepository paymentRefundRepository;
    private final PaymentGateway paymentGateway;
    private final Clock clock;
    // 반영은 부른 쪽 트랜잭션과 상관없이 따로 커밋한다
    private final TransactionTemplate newTransaction;

    public PaymentRefundProcessor(PaymentRefundRepository paymentRefundRepository,
                                  PaymentGateway paymentGateway,
                                  Clock clock,
                                  PlatformTransactionManager transactionManager) {
        this.paymentRefundRepository = paymentRefundRepository;
        this.paymentGateway = paymentGateway;
        this.clock = clock;
        this.newTransaction = new TransactionTemplate(transactionManager);
        this.newTransaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    // 트랜잭션 안에서 부르지 않는다 (토스를 부르는 동안 DB 연결·잠금을 쥐지 않도록)
    // 반영 저장이 실패하면 토스 쪽은 끝났을 수 있으므로 REQUESTED로 돌려준다 (다음 복구 때 같은 키로 다시 확인)
    public PaymentRefundStatus process(Target target) {
        Objects.requireNonNull(target, "target");
        Result result = request(target);
        try {
            return newTransaction.execute(status -> apply(target.refundId(), result));
        } catch (RuntimeException e) {
            log.error("환불 결과 저장 실패(복구 때 다시 확인) refundId={}", target.refundId(), e);
            return PaymentRefundStatus.REQUESTED;
        }
    }

    // 1. 예외는 결과로 바꾼다. 예상 못 한 오류도 결과 모름으로 본다 (토스에서는 처리됐을 수 있다)
    private Result request(Target target) {
        try {
            PartialCancelResult done = paymentGateway.cancelPartially(new PartialCancelRequest(
                    target.providerPaymentKey(), target.amount(), target.idempotencyKey(), REFUND_REASON));
            return Result.done(done);
        } catch (PaymentCancelRejectedException e) {
            return Result.rejected(e.getProviderCode(), e.getProviderMessage());
        } catch (PaymentGatewayUnavailableException e) {
            log.warn("환불 결과 모름(복구 때 다시 요청) refundId={}", target.refundId());
            return Result.unknown();
        } catch (RuntimeException e) {
            log.error("환불 요청 중 예상 못 한 오류(복구 때 다시 요청) refundId={}", target.refundId(), e);
            return Result.unknown();
        }
    }

    // 2. 환불 행을 잠그고 아직 REQUESTED일 때만 바꾼다 (다른 쪽이 먼저 반영했으면 그 결과를 돌려준다)
    private PaymentRefundStatus apply(Long refundId, Result result) {
        PaymentRefund refund = paymentRefundRepository.findByIdForUpdate(refundId)
                .orElseThrow(() -> new IllegalStateException("환불 기록이 없습니다. refundId=" + refundId));
        if (!refund.isRequested()) {
            return refund.getStatus();
        }
        switch (result.kind()) {
            case DONE -> {
                OffsetDateTime completedAt = result.done().canceledAt() != null
                        ? result.done().canceledAt() : OffsetDateTime.now(clock);
                refund.complete(result.done().transactionKey(), completedAt);
                log.info("환불 완료 refundId={} 환불액={}", refund.getId(), refund.getAmount());
            }
            case REJECTED -> {
                refund.fail(result.failureCode(), result.failureMessage(), OffsetDateTime.now(clock));
                log.error("환불 거절(관리자 확인 필요) refundId={} code={}", refund.getId(), result.failureCode());
            }
            case UNKNOWN -> {
                // REQUESTED 그대로
            }
        }
        return refund.getStatus();
    }

    // 처리할 환불. 부른 쪽이 환불 기록과 원래 결제에서 꺼내 준다
    public record Target(Long refundId, int amount, String providerPaymentKey, String idempotencyKey) {

        public Target {
            Objects.requireNonNull(refundId, "refundId");
            Objects.requireNonNull(providerPaymentKey, "providerPaymentKey");
            Objects.requireNonNull(idempotencyKey, "idempotencyKey");
        }
    }

    // 토스 요청 결과
    private record Result(Kind kind, PartialCancelResult done, String failureCode, String failureMessage) {

        enum Kind { DONE, REJECTED, UNKNOWN }

        static Result done(PartialCancelResult done) {
            return new Result(Kind.DONE, done, null, null);
        }

        static Result rejected(String code, String message) {
            return new Result(Kind.REJECTED, null, code, message);
        }

        static Result unknown() {
            return new Result(Kind.UNKNOWN, null, null, null);
        }
    }
}
