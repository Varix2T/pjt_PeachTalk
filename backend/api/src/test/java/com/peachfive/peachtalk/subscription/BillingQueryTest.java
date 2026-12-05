package com.peachfive.peachtalk.subscription;

import static org.assertj.core.api.Assertions.assertThat;

import com.peachfive.peachtalk.subscription.entity.AutoRenewal;
import com.peachfive.peachtalk.subscription.entity.AutoRenewalEndType;
import com.peachfive.peachtalk.subscription.entity.BillingKey;
import com.peachfive.peachtalk.subscription.entity.Payment;
import com.peachfive.peachtalk.subscription.entity.PaymentStatus;
import com.peachfive.peachtalk.subscription.repository.AutoRenewalRepository;
import com.peachfive.peachtalk.subscription.repository.BillingKeyRepository;
import com.peachfive.peachtalk.subscription.repository.PaymentRepository;
import com.peachfive.peachtalk.user.entity.Member;
import com.peachfive.peachtalk.user.repository.MemberRepository;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.annotation.Transactional;

// 로컬 DB(V6 적용)에서 계약·결제·카드 조회 메서드를 확인한다
// 다른 테스트 데이터가 있을 수 있어서 "포함/미포함"으로 확인한다
// @Transactional: 테스트마다 끝나면 롤백하므로 DB에 데이터가 남지 않는다
@SpringBootTest
@Transactional
class BillingQueryTest {

    private static final OffsetDateTime NOW =
            OffsetDateTime.now(ZoneOffset.UTC).truncatedTo(ChronoUnit.MICROS);

    @Autowired private MemberRepository memberRepository;
    @Autowired private BillingKeyRepository billingKeyRepository;
    @Autowired private AutoRenewalRepository autoRenewalRepository;
    @Autowired private PaymentRepository paymentRepository;

    private Long newMemberId() {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        Member member = new Member("test-" + suffix + "@example.com", "hashed-password",
                "t" + suffix, LocalDate.of(2001, 3, 14), null);
        return memberRepository.saveAndFlush(member).getId();
    }

    private BillingKey newCard(Long memberId) {
        return billingKeyRepository.saveAndFlush(
                new BillingKey(memberId, "test-billing-key-" + UUID.randomUUID(), "신한", "53651011****333*"));
    }

    // 시작 시각을 과거로 두면 기간 끝도 과거가 된다 (기간이 끝난 계약 만들기)
    private AutoRenewal newContract(Long memberId, Long cardId, OffsetDateTime periodEnd) {
        return autoRenewalRepository.saveAndFlush(
                AutoRenewal.start(memberId, "PRO", cardId, periodEnd.minusMonths(1), periodEnd));
    }

    // ---------- 살아 있는 계약 ----------

    @Test
    void findLiveByMemberId_findsActiveAndCancelScheduled_notEnded() {
        Long memberId = newMemberId();
        AutoRenewal contract = newContract(memberId, newCard(memberId).getId(), NOW.plusMonths(1));

        assertThat(autoRenewalRepository.findLiveByMemberId(memberId)).get()
                .extracting(AutoRenewal::getId).isEqualTo(contract.getId());

        contract.cancel(NOW);
        autoRenewalRepository.saveAndFlush(contract);
        assertThat(autoRenewalRepository.findLiveByMemberId(memberId)).isPresent();

        contract.end(AutoRenewalEndType.EXPIRED, NOW);
        autoRenewalRepository.saveAndFlush(contract);
        assertThat(autoRenewalRepository.findLiveByMemberId(memberId)).isEmpty();
    }

    @Test
    void findLiveByMemberId_isEmpty_forOtherMember() {
        Long memberId = newMemberId();
        newContract(memberId, newCard(memberId).getId(), NOW.plusMonths(1));

        assertThat(autoRenewalRepository.findLiveByMemberId(newMemberId())).isEmpty();
    }

    // ---------- 기간이 끝난 계약 (스케줄러) ----------

    @Test
    void findDueIds_includesPastLiveContracts_only() {
        Long m1 = newMemberId();
        Long m2 = newMemberId();
        Long m3 = newMemberId();
        Long m4 = newMemberId();
        AutoRenewal dueActive = newContract(m1, newCard(m1).getId(), NOW.minusMinutes(5));
        AutoRenewal dueCanceled = newContract(m2, newCard(m2).getId(), NOW.minusMinutes(1));
        dueCanceled.cancel(NOW.minusDays(3));
        autoRenewalRepository.saveAndFlush(dueCanceled);
        AutoRenewal notYet = newContract(m3, newCard(m3).getId(), NOW.plusDays(1));
        AutoRenewal ended = newContract(m4, newCard(m4).getId(), NOW.minusDays(1));
        ended.end(AutoRenewalEndType.PAYMENT_FAILED, NOW.minusDays(1));
        autoRenewalRepository.saveAndFlush(ended);

        var dueIds = autoRenewalRepository.findDueIds(NOW);

        assertThat(dueIds).contains(dueActive.getId(), dueCanceled.getId());
        assertThat(dueIds).doesNotContain(notYet.getId(), ended.getId());
        // 기간 끝이 이른 계약이 먼저
        assertThat(dueIds.indexOf(dueActive.getId())).isLessThan(dueIds.indexOf(dueCanceled.getId()));
    }

    // ---------- 카드 사용 중 여부 ----------

    @Test
    void isCardInUse_trueWhileLive_falseAfterEnded() {
        Long memberId = newMemberId();
        BillingKey used = newCard(memberId);
        BillingKey unused = newCard(memberId);
        AutoRenewal contract = newContract(memberId, used.getId(), NOW.plusMonths(1));

        assertThat(autoRenewalRepository.isCardInUse(used.getId())).isTrue();
        assertThat(autoRenewalRepository.isCardInUse(unused.getId())).isFalse();

        contract.end(AutoRenewalEndType.WITHDRAWN, NOW);
        autoRenewalRepository.saveAndFlush(contract);
        assertThat(autoRenewalRepository.isCardInUse(used.getId())).isFalse();
    }

    // ---------- 계약·회차별 결제 ----------

    @Test
    void findActiveForPeriod_findsReadyOrApproved_notFailed() {
        Long memberId = newMemberId();
        AutoRenewal contract = newContract(memberId, newCard(memberId).getId(), NOW.plusMonths(1));
        Payment failed = paymentRepository.saveAndFlush(Payment.renewal(
                memberId, "renew-" + UUID.randomUUID(), "TOSS", "PRO", 4900, contract.getId(), 2, NOW));
        failed.fail("NETWORK", "결제 기록 없음");
        paymentRepository.saveAndFlush(failed);

        assertThat(paymentRepository.findActiveForPeriod(contract.getId(), 2)).isEmpty();

        Payment retry = paymentRepository.saveAndFlush(Payment.renewal(
                memberId, "renew-" + UUID.randomUUID(), "TOSS", "PRO", 4900, contract.getId(), 2, NOW));
        assertThat(paymentRepository.findActiveForPeriod(contract.getId(), 2)).get()
                .extracting(Payment::getId).isEqualTo(retry.getId());

        retry.approve("pk-" + UUID.randomUUID(), NOW, contract.getId(), "신한", "53651011****333*");
        paymentRepository.saveAndFlush(retry);
        assertThat(paymentRepository.findActiveForPeriod(contract.getId(), 2)).get()
                .extracting(Payment::getStatus).isEqualTo(PaymentStatus.APPROVED);
        assertThat(paymentRepository.findActiveForPeriod(contract.getId(), 3)).isEmpty();
    }

    // ---------- 카드 목록·내 카드 ----------

    @Test
    void cardList_isNewestFirst_andOnlyMine() {
        Long memberId = newMemberId();
        BillingKey older = newCard(memberId);
        BillingKey newer = newCard(memberId);
        newCard(newMemberId());   // 다른 회원 카드

        assertThat(billingKeyRepository.findAllByMemberIdOrderByIdDesc(memberId))
                .extracting(BillingKey::getId).containsExactly(newer.getId(), older.getId());
    }

    @Test
    void findByIdAndMemberId_hidesOtherMembersCard() {
        Long memberId = newMemberId();
        BillingKey mine = newCard(memberId);

        assertThat(billingKeyRepository.findByIdAndMemberId(mine.getId(), memberId)).isPresent();
        assertThat(billingKeyRepository.findByIdAndMemberId(mine.getId(), newMemberId())).isEmpty();
    }
}
