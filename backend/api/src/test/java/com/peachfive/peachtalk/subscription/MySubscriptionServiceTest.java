package com.peachfive.peachtalk.subscription;

import static org.assertj.core.api.Assertions.assertThat;

import com.peachfive.peachtalk.subscription.dto.MySubscriptionResponse;
import com.peachfive.peachtalk.subscription.entity.AutoRenewal;
import com.peachfive.peachtalk.subscription.entity.AutoRenewalEndType;
import com.peachfive.peachtalk.subscription.entity.BillingKey;
import com.peachfive.peachtalk.subscription.entity.Payment;
import com.peachfive.peachtalk.subscription.entity.Subscription;
import com.peachfive.peachtalk.subscription.repository.AutoRenewalRepository;
import com.peachfive.peachtalk.subscription.repository.BillingKeyRepository;
import com.peachfive.peachtalk.subscription.repository.PaymentRepository;
import com.peachfive.peachtalk.subscription.repository.SubscriptionRepository;
import com.peachfive.peachtalk.subscription.service.SubscriptionService;
import com.peachfive.peachtalk.user.entity.Member;
import com.peachfive.peachtalk.user.repository.MemberRepository;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.annotation.Transactional;

// 내 구독 조회 (SUB-2). 이용 기간(subscriptions)과 자동 갱신 계약(auto_renewals)을 합친 결과를 확인한다
// 시각은 지금 기준으로 과거·미래를 만들어 "만료 후 FREE"를 배치 없이 재현한다
// @Transactional: 테스트마다 끝나면 롤백된다
@SpringBootTest
@Transactional
class MySubscriptionServiceTest {

    private static final OffsetDateTime NOW = OffsetDateTime.now(ZoneOffset.UTC).truncatedTo(ChronoUnit.MICROS);

    @Autowired private SubscriptionService subscriptionService;
    @Autowired private MemberRepository memberRepository;
    @Autowired private SubscriptionRepository subscriptionRepository;
    @Autowired private PaymentRepository paymentRepository;
    @Autowired private BillingKeyRepository billingKeyRepository;
    @Autowired private AutoRenewalRepository autoRenewalRepository;

    private Long memberId;

    // 가입한 회원 = Free 구독이 있는 회원
    @BeforeEach
    void createMember() {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        memberId = memberRepository.saveAndFlush(new Member("sub-" + suffix + "@example.com", "hashed",
                "s" + suffix, LocalDate.of(2001, 3, 14), null)).getId();
        subscriptionRepository.saveAndFlush(Subscription.free(memberId));
    }

    private BillingKey newCard() {
        return billingKeyRepository.saveAndFlush(
                new BillingKey(memberId, "test-billing-key-" + UUID.randomUUID(), "신한", "53651011****333*"));
    }

    // 결제 1건 = 이용 기간 1개
    private Subscription paidPeriod(String planCode, OffsetDateTime startedAt, OffsetDateTime expiresAt) {
        Payment payment = paymentRepository.saveAndFlush(
                new Payment(memberId, "ord_" + UUID.randomUUID().toString().replace("-", ""), "FAKE", planCode, 4900));
        return subscriptionRepository.saveAndFlush(
                Subscription.paid(memberId, planCode, payment.getId(), startedAt, expiresAt));
    }

    private AutoRenewal contract(BillingKey card, OffsetDateTime startedAt, OffsetDateTime periodEnd) {
        return autoRenewalRepository.saveAndFlush(
                AutoRenewal.start(memberId, "PRO", card.getId(), startedAt, periodEnd));
    }

    @Test
    void freeMember_onlyPlanCode() {
        MySubscriptionResponse me = subscriptionService.getMySubscription(memberId);

        assertThat(me.planCode()).isEqualTo("FREE");
        assertThat(me.status()).isNull();
        assertThat(me.startedAt()).isNull();
        assertThat(me.expiresAt()).isNull();
        assertThat(me.autoRenew()).isFalse();
        assertThat(me.nextBillingAt()).isNull();
        assertThat(me.card()).isNull();
    }

    @Test
    void activeSubscription_showsPeriodNextBillingAndCard() {
        OffsetDateTime start = NOW.minusDays(3);
        OffsetDateTime end = start.plusMonths(1);
        paidPeriod("PRO", start, end);
        BillingKey card = newCard();
        contract(card, start, end);

        MySubscriptionResponse me = subscriptionService.getMySubscription(memberId);

        assertThat(me.planCode()).isEqualTo("PRO");
        assertThat(me.status()).isEqualTo("ACTIVE");
        assertThat(me.startedAt()).isAtSameInstantAs(start);
        assertThat(me.expiresAt()).isAtSameInstantAs(end);
        assertThat(me.autoRenew()).isTrue();
        assertThat(me.nextBillingAt()).isAtSameInstantAs(end);
        assertThat(me.card()).isEqualTo(new MySubscriptionResponse.Card(card.getId(), "신한", "53651011****333*"));
    }

    @Test
    void cancelScheduled_keepsPlanUntilExpiry_butNoNextBilling() {
        OffsetDateTime start = NOW.minusDays(3);
        OffsetDateTime end = start.plusMonths(1);
        paidPeriod("PRO", start, end);
        AutoRenewal renewal = contract(newCard(), start, end);
        renewal.cancel(NOW);
        autoRenewalRepository.saveAndFlush(renewal);

        MySubscriptionResponse me = subscriptionService.getMySubscription(memberId);

        assertThat(me.planCode()).isEqualTo("PRO");
        assertThat(me.status()).isEqualTo("CANCEL_SCHEDULED");
        assertThat(me.expiresAt()).isAtSameInstantAs(end);
        assertThat(me.autoRenew()).isFalse();
        assertThat(me.nextBillingAt()).isNull();
        assertThat(me.card()).isNotNull();
    }

    @Test
    void afterExpiry_isFree_withoutBatch() {
        OffsetDateTime start = NOW.minusMonths(2);
        OffsetDateTime end = NOW.minusMonths(1);
        paidPeriod("PRO", start, end);
        AutoRenewal renewal = contract(newCard(), start, end);
        renewal.end(AutoRenewalEndType.EXPIRED, end);
        autoRenewalRepository.saveAndFlush(renewal);

        MySubscriptionResponse me = subscriptionService.getMySubscription(memberId);

        assertThat(me.planCode()).isEqualTo("FREE");
        assertThat(me.status()).isNull();
        assertThat(me.expiresAt()).isNull();
        assertThat(me.card()).isNull();
        assertThat(subscriptionService.getCurrentPlanCode(memberId)).isEqualTo("FREE");
        assertThat(subscriptionService.hasActivePaidSubscription(memberId)).isFalse();
    }

    // ── 갱신 대기 (S15P31C109-299) ─────────────────────────────

    @Test
    void periodEnded_butRenewalNotYetPaid_keepsPaidPlan_andShowsEndedPeriod() {
        // 기간이 끝났는데(KST 0시) 스케줄러가 아직 갱신 결제를 안 한 잠깐 동안
        OffsetDateTime start = NOW.minusMonths(1).minusMinutes(5);
        OffsetDateTime end = NOW.minusMinutes(5);
        paidPeriod("PRO", start, end);
        contract(newCard(), start, end);

        MySubscriptionResponse me = subscriptionService.getMySubscription(memberId);

        assertThat(me.planCode()).isEqualTo("PRO");
        assertThat(me.renewalPending()).isTrue();
        assertThat(me.startedAt()).isAtSameInstantAs(start);
        assertThat(me.expiresAt()).isAtSameInstantAs(end);
        assertThat(me.status()).isEqualTo("ACTIVE");
        assertThat(me.autoRenew()).isTrue();
        assertThat(me.nextBillingAt()).isAtSameInstantAs(end);
        assertThat(me.card()).isNotNull();
        assertThat(subscriptionService.getCurrentPlanCode(memberId)).isEqualTo("PRO");
        assertThat(subscriptionService.hasActivePaidSubscription(memberId)).isTrue();
    }

    @Test
    void renewalPending_pastGracePeriod_isFree_butStillPending() {
        // 토스 장애 등으로 기간 끝 후 24시간이 지나도 갱신이 반영되지 않음
        OffsetDateTime start = NOW.minusMonths(1).minusHours(25);
        OffsetDateTime end = NOW.minusHours(25);
        paidPeriod("PRO", start, end);
        contract(newCard(), start, end);

        MySubscriptionResponse me = subscriptionService.getMySubscription(memberId);

        assertThat(me.planCode()).isEqualTo("FREE");
        assertThat(me.renewalPending()).isTrue();
        assertThat(me.expiresAt()).isAtSameInstantAs(end);
        assertThat(me.status()).isEqualTo("ACTIVE");
        assertThat(subscriptionService.getCurrentPlanCode(memberId)).isEqualTo("FREE");
        assertThat(subscriptionService.hasActivePaidSubscription(memberId)).isFalse();
    }

    @Test
    void cancelScheduled_afterPeriodEnd_isFree_withoutGrace() {
        // 해지 예약 계약은 갱신하지 않으므로 기간이 끝나면 스케줄러가 종료하기 전이라도 바로 FREE
        OffsetDateTime start = NOW.minusMonths(1).minusMinutes(5);
        OffsetDateTime end = NOW.minusMinutes(5);
        paidPeriod("PRO", start, end);
        AutoRenewal renewal = contract(newCard(), start, end);
        renewal.cancel(end.minusDays(3));
        autoRenewalRepository.saveAndFlush(renewal);

        MySubscriptionResponse me = subscriptionService.getMySubscription(memberId);

        assertThat(me.planCode()).isEqualTo("FREE");
        assertThat(me.renewalPending()).isFalse();
        assertThat(me.startedAt()).isNull();
        assertThat(me.expiresAt()).isNull();
        assertThat(me.status()).isEqualTo("CANCEL_SCHEDULED");
        assertThat(subscriptionService.getCurrentPlanCode(memberId)).isEqualTo("FREE");
    }

    @Test
    void activeOrFreeMember_isNotRenewalPending() {
        assertThat(subscriptionService.getMySubscription(memberId).renewalPending()).isFalse();

        OffsetDateTime start = NOW.minusDays(3);
        paidPeriod("PRO", start, start.plusMonths(1));
        contract(newCard(), start, start.plusMonths(1));

        assertThat(subscriptionService.getMySubscription(memberId).renewalPending()).isFalse();
    }

    @Test
    void renewed_showsCurrentPeriod_notPreviousOne() {
        OffsetDateTime firstStart = NOW.minusMonths(1).minusDays(3);
        OffsetDateTime firstEnd = NOW.minusDays(3);
        OffsetDateTime secondEnd = firstEnd.plusMonths(1);
        paidPeriod("PRO", firstStart, firstEnd);
        paidPeriod("PRO", firstEnd, secondEnd);
        AutoRenewal renewal = contract(newCard(), firstStart, firstEnd);
        renewal.extendTo(secondEnd);
        autoRenewalRepository.saveAndFlush(renewal);

        MySubscriptionResponse me = subscriptionService.getMySubscription(memberId);

        assertThat(me.planCode()).isEqualTo("PRO");
        assertThat(me.startedAt()).isAtSameInstantAs(firstEnd);
        assertThat(me.expiresAt()).isAtSameInstantAs(secondEnd);
        assertThat(me.nextBillingAt()).isAtSameInstantAs(secondEnd);
    }

    @Test
    void paidPeriodWithoutLiveContract_showsPlan_withoutRenewal() {
        // 예: 계약이 끝났지만 이미 결제한 기간은 남아 있는 경우
        OffsetDateTime start = NOW.minusDays(3);
        paidPeriod("MAX", start, start.plusMonths(1));

        MySubscriptionResponse me = subscriptionService.getMySubscription(memberId);

        assertThat(me.planCode()).isEqualTo("MAX");
        assertThat(me.status()).isNull();
        assertThat(me.autoRenew()).isFalse();
        assertThat(me.nextBillingAt()).isNull();
        assertThat(me.card()).isNull();
    }
}
