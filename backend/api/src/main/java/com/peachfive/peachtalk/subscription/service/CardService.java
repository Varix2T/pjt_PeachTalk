package com.peachfive.peachtalk.subscription.service;

import com.peachfive.peachtalk.common.exception.BusinessException;
import com.peachfive.peachtalk.common.exception.ErrorCode;
import com.peachfive.peachtalk.subscription.dto.CardListResponse;
import com.peachfive.peachtalk.subscription.dto.CardResponse;
import com.peachfive.peachtalk.subscription.entity.AutoRenewal;
import com.peachfive.peachtalk.subscription.entity.BillingKey;
import com.peachfive.peachtalk.subscription.repository.AutoRenewalRepository;
import com.peachfive.peachtalk.subscription.repository.BillingKeyRepository;
import com.peachfive.peachtalk.subscription.repository.PaymentCustomerRepository;
import java.util.List;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

// 저장 카드 목록(CARD-1)·삭제(CARD-2)
// 이용 제한 회원(403) 확인은 컨트롤러에서 MemberAccessChecker로 한다
@Service
public class CardService {

    private static final Logger log = LoggerFactory.getLogger(CardService.class);

    private final BillingKeyRepository billingKeyRepository;
    private final AutoRenewalRepository autoRenewalRepository;
    private final PaymentCustomerRepository paymentCustomerRepository;
    private final PaymentGateway paymentGateway;

    public CardService(BillingKeyRepository billingKeyRepository,
                       AutoRenewalRepository autoRenewalRepository,
                       PaymentCustomerRepository paymentCustomerRepository,
                       PaymentGateway paymentGateway) {
        this.billingKeyRepository = billingKeyRepository;
        this.autoRenewalRepository = autoRenewalRepository;
        this.paymentCustomerRepository = paymentCustomerRepository;
        this.paymentGateway = paymentGateway;
    }

    // CARD-1 내 카드, 최근 등록 순
    // 살아 있는 계약은 회원당 하나뿐이라, 그 계약의 카드 ID 하나와 비교해 inUse를 정한다 (카드 수와 상관없이 쿼리 2번)
    @Transactional(readOnly = true)
    public CardListResponse getMyCards(Long memberId) {
        Optional<Long> cardInUse = autoRenewalRepository.findLiveByMemberId(memberId)
                .map(AutoRenewal::getBillingKeyId);

        List<CardResponse> cards = billingKeyRepository.findAllByMemberIdOrderByIdDesc(memberId).stream()
                .map(card -> new CardResponse(card.getId(), card.getCardCompany(), card.getCardMaskedNumber(),
                        cardInUse.filter(card.getId()::equals).isPresent()))
                .toList();
        return new CardListResponse(cards);
    }

    // CARD-2 카드 삭제
    // 1. 회원 행을 잠근다 (구독 시작과 같은 잠금) → 같은 카드로 구독 시작과 삭제가 동시에 와도 하나씩 처리된다
    //    구독이 먼저 끝나면 삭제는 409, 삭제가 먼저 끝나면 구독 시작은 404
    // 2. 내 카드인지(404), 살아 있는 계약이 쓰는지(409) 확인
    // 3. 토스 빌링키 삭제가 성공한 뒤 DB 행을 지운다. 토스가 실패하면 502이고 행은 그대로 남는다
    //    토스 삭제 후 DB 삭제가 실패해도, 다시 요청하면 토스는 "이미 삭제됨"(성공 처리)이라 그때 행이 지워진다
    // 과거 결제 내역은 카드 정보를 복사해 두었으므로 그대로 남는다. 끝난 계약의 카드 ID는 DB가 비운다 (ON DELETE SET NULL)
    @Transactional
    public void deleteMyCard(Long memberId, Long cardId) {
        // customerKey가 없으면 카드를 등록한 적이 없는 회원 → 카드도 없다
        paymentCustomerRepository.findByIdForUpdate(memberId)
                .orElseThrow(() -> new BusinessException(ErrorCode.CARD_NOT_FOUND));

        BillingKey card = billingKeyRepository.findByIdAndMemberId(cardId, memberId)
                .orElseThrow(() -> new BusinessException(ErrorCode.CARD_NOT_FOUND));

        if (autoRenewalRepository.isCardInUse(card.getId())) {
            throw new BusinessException(ErrorCode.CARD_IN_USE);
        }

        paymentGateway.deleteBillingKey(card.getBillingKey());
        billingKeyRepository.delete(card);
        log.info("카드 삭제 memberId={} cardId={}", memberId, cardId);
    }
}
