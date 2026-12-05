package com.peachfive.peachtalk.subscription.service;

import com.peachfive.peachtalk.common.exception.BusinessException;
import com.peachfive.peachtalk.common.exception.ErrorCode;
import com.peachfive.peachtalk.subscription.entity.AutoRenewalEndType;
import com.peachfive.peachtalk.subscription.entity.AutoRenewalStatus;
import com.peachfive.peachtalk.subscription.entity.BillingKey;
import com.peachfive.peachtalk.subscription.entity.PaymentStatus;
import com.peachfive.peachtalk.subscription.repository.AutoRenewalRepository;
import com.peachfive.peachtalk.subscription.repository.BillingKeyRepository;
import com.peachfive.peachtalk.subscription.repository.PaymentCustomerRepository;
import com.peachfive.peachtalk.subscription.repository.PaymentRepository;
import java.time.Clock;
import java.time.OffsetDateTime;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

// 회원 탈퇴 때 구독·결제 정리 (S15P31C109-231)
// 회원 탈퇴(MemberService.withdraw)가 호출한다. user 패키지가 subscription 저장소를 직접 만지지 않도록 여기에 모은다
// - 탈퇴 트랜잭션 안: 살아 있는 자동 갱신 계약을 끝낸다 (endContractOnWithdrawal)
// - 탈퇴 커밋 후: 저장 카드(빌링키)를 모두 지운다 (deleteAllCardsAfterWithdrawal)
// 이미 결제한 이용 기간(subscriptions)은 손대지 않는다. 탈퇴 회원은 로그인할 수 없어 쓸 일이 없다
@Service
public class SubscriptionWithdrawalService {

    private static final Logger log = LoggerFactory.getLogger(SubscriptionWithdrawalService.class);

    private final PaymentCustomerRepository paymentCustomerRepository;
    private final AutoRenewalRepository autoRenewalRepository;
    private final BillingKeyRepository billingKeyRepository;
    private final PaymentRepository paymentRepository;
    private final PaymentGateway paymentGateway;
    private final Clock clock;
    // 커밋 후 정리용: 항상 새 트랜잭션을 연다 (아래 deleteAllCardsAfterWithdrawal 설명 참고)
    private final TransactionTemplate newTransaction;

    public SubscriptionWithdrawalService(PaymentCustomerRepository paymentCustomerRepository,
                                         AutoRenewalRepository autoRenewalRepository,
                                         BillingKeyRepository billingKeyRepository,
                                         PaymentRepository paymentRepository,
                                         PaymentGateway paymentGateway,
                                         Clock clock,
                                         PlatformTransactionManager transactionManager) {
        this.paymentCustomerRepository = paymentCustomerRepository;
        this.autoRenewalRepository = autoRenewalRepository;
        this.billingKeyRepository = billingKeyRepository;
        this.paymentRepository = paymentRepository;
        this.paymentGateway = paymentGateway;
        this.clock = clock;
        this.newTransaction = new TransactionTemplate(transactionManager);
        this.newTransaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    // 살아 있는 계약(ACTIVE·CANCEL_SCHEDULED)을 ENDED(WITHDRAWN)로 끝낸다 → 자동 갱신 대상에서 빠진다
    // 탈퇴 트랜잭션에 함께 묶여야 하므로 MANDATORY: 트랜잭션 없이 부르면 바로 오류가 난다
    // 회원 행(payment_customers)을 잠그고 처리한다 (구독 시작·해지·카드 삭제와 같은 잠금)
    // → 탈퇴와 구독 시작·해지가 동시에 와도 하나씩 처리된다
    // 결제한 적 없는 회원(구매자 키 없음)이나 계약이 없는 회원은 아무것도 하지 않는다
    // 다음 회차 갱신 결제가 READY면(자동 갱신이 토스에 결제 중이거나 결과를 모름) 409로 거절한다 (S15P31C109-226)
    // - 자동 갱신은 READY를 회원 잠금 안에서 커밋한 뒤 토스를 부르므로, 잠근 뒤 READY가 안 보이면 결제도 시작되지 않은 것이다
    // - 탈퇴에는 환불이 없으므로(남은 기간 환불은 즉시 해지만, 385) 탈퇴 뒤에 갱신 결제가 승인되면 안 된다
    //   결과가 확인되면(보통 다음 실행) 다시 탈퇴할 수 있다
    @Transactional(propagation = Propagation.MANDATORY)
    public void endContractOnWithdrawal(Long memberId) {
        if (paymentCustomerRepository.findByIdForUpdate(memberId).isEmpty()) {
            return;
        }

        autoRenewalRepository.findLiveByMemberId(memberId).ifPresent(contract -> {
            paymentRepository.findActiveForPeriod(contract.getId(), contract.getCurrentPeriodNo() + 1)
                    .filter(payment -> payment.getStatus() == PaymentStatus.READY)
                    .ifPresent(payment -> {
                        log.info("갱신 결제 처리 중이라 탈퇴 거절 memberId={} contractId={} orderId={}",
                                memberId, contract.getId(), payment.getOrderId());
                        throw new BusinessException(ErrorCode.RENEWAL_PAYMENT_IN_PROGRESS);
                    });

            AutoRenewalStatus before = contract.getStatus();
            contract.end(AutoRenewalEndType.WITHDRAWN, OffsetDateTime.now(clock));
            log.info("탈퇴로 자동 갱신 계약 종료 memberId={} contractId={} 이전상태={} 기간끝={}",
                    memberId, contract.getId(), before, contract.getCurrentPeriodEnd());
        });
    }

    // 탈퇴가 커밋된 뒤 회원의 저장 카드를 모두 지운다 (카드 삭제 CARD-2와 같은 순서: 토스 빌링키 삭제 → DB 행 삭제)
    // 탈퇴 트랜잭션의 afterCommit에서 부른다. 이 시점의 DB 작업은 이미 끝난 트랜잭션에 묶여 반영되지 않을 수 있으므로
    // 카드 조회와 행 삭제를 각각 새 트랜잭션(REQUIRES_NEW)으로 연다. 토스 호출은 트랜잭션 밖에서 한다
    // 카드마다 따로 처리한다 → 한 장이 실패해도 나머지는 계속 지운다
    // 실패는 로그만 남기고 예외를 밖으로 던지지 않는다 (탈퇴는 이미 끝났고 되돌리지 않는다)
    // - 토스 삭제 실패: 행이 남는다. 탈퇴 회원 카드라 결제에 쓰이지 않으며, 나중에 회원 ID로 찾아 다시 지울 수 있다
    // - 토스 삭제 후 DB 삭제 실패: 다시 지우면 토스는 "이미 삭제됨"(성공 처리)이라 그때 행이 지워진다
    // 빌링키 원문은 로그에 남기지 않는다 (카드 ID만)
    public void deleteAllCardsAfterWithdrawal(Long memberId) {
        List<BillingKey> cards;
        try {
            cards = newTransaction.execute(status -> billingKeyRepository.findAllByMemberIdOrderByIdDesc(memberId));
        } catch (RuntimeException e) {
            log.warn("탈퇴 회원 카드 조회 실패 memberId={}: {}", memberId, e.toString());
            return;
        }
        if (cards == null || cards.isEmpty()) {
            return;
        }

        int deleted = 0;
        for (BillingKey card : cards) {
            if (deleteCard(memberId, card)) {
                deleted++;
            }
        }
        log.info("탈퇴 회원 카드 삭제 memberId={} 성공={} 전체={}", memberId, deleted, cards.size());
    }

    // 카드 한 장 삭제. 성공하면 true
    private boolean deleteCard(Long memberId, BillingKey card) {
        Long cardId = card.getId();
        try {
            // 계약은 탈퇴 트랜잭션에서 이미 끝났으므로 보통은 쓰는 계약이 없다
            // 그래도 살아 있는 계약이 쓰고 있으면 지우지 않는다 (CARD-2의 CARD_IN_USE와 같은 규칙)
            Boolean inUse = newTransaction.execute(status -> autoRenewalRepository.isCardInUse(cardId));
            if (Boolean.TRUE.equals(inUse)) {
                log.warn("탈퇴 회원 카드가 살아 있는 계약에 쓰여 삭제하지 않음 memberId={} cardId={}", memberId, cardId);
                return false;
            }

            paymentGateway.deleteBillingKey(card.getBillingKey());
            newTransaction.executeWithoutResult(status -> billingKeyRepository.deleteById(cardId));
            return true;
        } catch (RuntimeException e) {
            log.warn("탈퇴 회원 카드 삭제 실패 memberId={} cardId={}: {}", memberId, cardId, e.toString());
            return false;
        }
    }
}
