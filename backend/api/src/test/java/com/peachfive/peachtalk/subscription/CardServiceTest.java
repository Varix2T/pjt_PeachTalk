package com.peachfive.peachtalk.subscription;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.peachfive.peachtalk.common.exception.BusinessException;
import com.peachfive.peachtalk.common.exception.ErrorCode;
import com.peachfive.peachtalk.subscription.dto.CardListResponse;
import com.peachfive.peachtalk.subscription.dto.CardResponse;
import com.peachfive.peachtalk.subscription.dto.IssuedCard;
import com.peachfive.peachtalk.subscription.entity.AutoRenewal;
import com.peachfive.peachtalk.subscription.entity.AutoRenewalEndType;
import com.peachfive.peachtalk.subscription.entity.BillingKey;
import com.peachfive.peachtalk.subscription.entity.Payment;
import com.peachfive.peachtalk.subscription.entity.PaymentCustomer;
import com.peachfive.peachtalk.subscription.repository.AutoRenewalRepository;
import com.peachfive.peachtalk.subscription.repository.BillingKeyRepository;
import com.peachfive.peachtalk.subscription.repository.PaymentCustomerRepository;
import com.peachfive.peachtalk.subscription.repository.PaymentRepository;
import com.peachfive.peachtalk.subscription.service.CardService;
import com.peachfive.peachtalk.subscription.service.FakePaymentGateway;
import com.peachfive.peachtalk.subscription.service.FakePaymentGateway.NextCall;
import com.peachfive.peachtalk.user.entity.Member;
import com.peachfive.peachtalk.user.repository.MemberRepository;
import jakarta.persistence.EntityManager;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.annotation.Transactional;

// 저장 카드 목록(CARD-1)·삭제(CARD-2). 가짜 결제 연결부로 토스 삭제 성공·실패를 재현한다
// @Transactional: 테스트마다 끝나면 롤백된다. 가짜 연결부의 메모리도 테스트마다 비운다
@SpringBootTest
@Transactional
class CardServiceTest {

    @Autowired private CardService cardService;
    @Autowired private FakePaymentGateway fakeGateway;
    @Autowired private MemberRepository memberRepository;
    @Autowired private PaymentCustomerRepository paymentCustomerRepository;
    @Autowired private BillingKeyRepository billingKeyRepository;
    @Autowired private AutoRenewalRepository autoRenewalRepository;
    @Autowired private PaymentRepository paymentRepository;
    @Autowired private EntityManager entityManager;

    private Long memberId;
    private String customerKey;

    @BeforeEach
    void setUp() {
        fakeGateway.reset();
        memberId = newMemberWithCustomerKey();
        customerKey = paymentCustomerRepository.findById(memberId).orElseThrow().getCustomerKey();
    }

    private Long newMemberWithCustomerKey() {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        Long id = memberRepository.saveAndFlush(new Member("card-" + suffix + "@example.com", "hashed",
                "k" + suffix, LocalDate.of(2001, 3, 14), null)).getId();
        paymentCustomerRepository.saveAndFlush(PaymentCustomer.issue(id));
        return id;
    }

    // 토스(가짜)에도 빌링키가 있는 카드
    private BillingKey card(Long ownerId) {
        String ownerKey = paymentCustomerRepository.findById(ownerId).orElseThrow().getCustomerKey();
        IssuedCard issued = fakeGateway.issueBillingKey(ownerKey, "auth-" + UUID.randomUUID());
        return billingKeyRepository.saveAndFlush(
                new BillingKey(ownerId, issued.billingKey(), issued.cardCompany(), issued.cardMaskedNumber()));
    }

    private AutoRenewal contract(BillingKey card) {
        OffsetDateTime now = OffsetDateTime.now();
        return autoRenewalRepository.saveAndFlush(
                AutoRenewal.start(memberId, "PRO", card.getId(), now, now.plusMonths(1)));
    }

    private void flushAndClear() {
        entityManager.flush();
        entityManager.clear();
    }

    private static void assertError(Runnable call, ErrorCode code) {
        assertThatThrownBy(call::run)
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(code);
    }

    // ── CARD-1 목록 ───────────────────────────────

    @Test
    void list_newestFirst_andMarksCardOfActiveContract() {
        BillingKey older = card(memberId);
        BillingKey newer = card(memberId);
        contract(older);

        CardListResponse result = cardService.getMyCards(memberId);

        assertThat(result.cards()).extracting(CardResponse::cardId).containsExactly(newer.getId(), older.getId());
        assertThat(result.cards()).extracting(CardResponse::inUse).containsExactly(false, true);
        assertThat(result.cards().get(0).company()).isEqualTo(FakePaymentGateway.CARD_COMPANY);
        assertThat(result.cards().get(0).maskedNumber()).isEqualTo(FakePaymentGateway.CARD_MASKED_NUMBER);
    }

    @Test
    void list_cancelScheduledContract_stillInUse() {
        BillingKey card = card(memberId);
        AutoRenewal renewal = contract(card);
        renewal.cancel(OffsetDateTime.now());
        autoRenewalRepository.saveAndFlush(renewal);

        assertThat(cardService.getMyCards(memberId).cards()).extracting(CardResponse::inUse).containsExactly(true);
    }

    @Test
    void list_endedContract_notInUse() {
        BillingKey card = card(memberId);
        AutoRenewal renewal = contract(card);
        renewal.end(AutoRenewalEndType.EXPIRED, OffsetDateTime.now());
        autoRenewalRepository.saveAndFlush(renewal);

        assertThat(cardService.getMyCards(memberId).cards()).extracting(CardResponse::inUse).containsExactly(false);
    }

    @Test
    void list_noCards_isEmpty() {
        assertThat(cardService.getMyCards(memberId).cards()).isEmpty();
    }

    @Test
    void list_showsOnlyMyCards() {
        card(newMemberWithCustomerKey());
        BillingKey mine = card(memberId);

        assertThat(cardService.getMyCards(memberId).cards()).extracting(CardResponse::cardId)
                .containsExactly(mine.getId());
    }

    // ── CARD-2 삭제 ───────────────────────────────

    @Test
    void delete_removesRow_andTossBillingKey() {
        BillingKey card = card(memberId);
        String billingKey = card.getBillingKey();

        cardService.deleteMyCard(memberId, card.getId());
        flushAndClear();

        assertThat(billingKeyRepository.findById(card.getId())).isEmpty();
        assertThat(fakeGateway.hasBillingKey(billingKey)).isFalse();
    }

    @Test
    void delete_alreadyRemovedAtToss_stillDeletesRow() {
        // 토스에는 없는 빌링키 (예: 전에 토스 삭제는 됐는데 DB 삭제가 실패한 경우)
        BillingKey card = billingKeyRepository.saveAndFlush(
                new BillingKey(memberId, "fake_bk_already-removed-" + UUID.randomUUID(), "신한", "53651011****333*"));

        cardService.deleteMyCard(memberId, card.getId());
        flushAndClear();

        assertThat(billingKeyRepository.findById(card.getId())).isEmpty();
    }

    @Test
    void delete_tossFails_is502_andCardStays() {
        BillingKey card = card(memberId);
        fakeGateway.nextCall(NextCall.UNAVAILABLE);

        assertError(() -> cardService.deleteMyCard(memberId, card.getId()), ErrorCode.PG_UNAVAILABLE);
        flushAndClear();

        assertThat(billingKeyRepository.findById(card.getId())).isPresent();
        assertThat(fakeGateway.hasBillingKey(card.getBillingKey())).isTrue();
    }

    @Test
    void delete_cardOfActiveContract_is409() {
        BillingKey card = card(memberId);
        contract(card);

        assertError(() -> cardService.deleteMyCard(memberId, card.getId()), ErrorCode.CARD_IN_USE);
        assertThat(fakeGateway.hasBillingKey(card.getBillingKey())).isTrue();   // 토스 삭제도 하지 않았다
    }

    @Test
    void delete_cardOfCancelScheduledContract_is409() {
        BillingKey card = card(memberId);
        AutoRenewal renewal = contract(card);
        renewal.cancel(OffsetDateTime.now());
        autoRenewalRepository.saveAndFlush(renewal);

        assertError(() -> cardService.deleteMyCard(memberId, card.getId()), ErrorCode.CARD_IN_USE);
    }

    @Test
    void delete_otherMembersCard_is404() {
        BillingKey othersCard = card(newMemberWithCustomerKey());

        assertError(() -> cardService.deleteMyCard(memberId, othersCard.getId()), ErrorCode.CARD_NOT_FOUND);
        assertThat(billingKeyRepository.findById(othersCard.getId())).isPresent();
    }

    @Test
    void delete_unknownCard_is404() {
        assertError(() -> cardService.deleteMyCard(memberId, Long.MAX_VALUE), ErrorCode.CARD_NOT_FOUND);
    }

    @Test
    void delete_memberWithoutCustomerKey_is404() {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        Long newcomer = memberRepository.saveAndFlush(new Member("card-" + suffix + "@example.com", "hashed",
                "n" + suffix, LocalDate.of(2001, 3, 14), null)).getId();

        assertError(() -> cardService.deleteMyCard(newcomer, 1L), ErrorCode.CARD_NOT_FOUND);
    }

    @Test
    void delete_cardOfEndedContract_keepsPaymentHistory_andClearsContractCard() {
        BillingKey card = card(memberId);
        AutoRenewal renewal = contract(card);
        Payment paid = paymentRepository.saveAndFlush(new Payment(memberId,
                "ord_" + UUID.randomUUID().toString().replace("-", ""), "FAKE", "PRO", 4900));
        paid.approve("fake_pay_" + UUID.randomUUID(), OffsetDateTime.now(), renewal.getId(),
                card.getCardCompany(), card.getCardMaskedNumber());
        paymentRepository.saveAndFlush(paid);
        renewal.end(AutoRenewalEndType.EXPIRED, OffsetDateTime.now());
        autoRenewalRepository.saveAndFlush(renewal);

        cardService.deleteMyCard(memberId, card.getId());
        flushAndClear();

        Payment history = paymentRepository.findById(paid.getId()).orElseThrow();
        assertThat(history.getCardCompany()).isEqualTo(FakePaymentGateway.CARD_COMPANY);
        assertThat(history.getCardMaskedNumber()).isEqualTo(FakePaymentGateway.CARD_MASKED_NUMBER);
        assertThat(autoRenewalRepository.findById(renewal.getId()).orElseThrow().getBillingKeyId()).isNull();
    }
}
