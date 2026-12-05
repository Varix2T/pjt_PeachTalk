package com.peachfive.peachtalk.subscription;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.peachfive.peachtalk.common.exception.BusinessException;
import com.peachfive.peachtalk.common.exception.ErrorCode;
import com.peachfive.peachtalk.subscription.dto.MySubscriptionResponse;
import com.peachfive.peachtalk.subscription.entity.AutoRenewal;
import com.peachfive.peachtalk.subscription.entity.AutoRenewalEndType;
import com.peachfive.peachtalk.subscription.entity.AutoRenewalStatus;
import com.peachfive.peachtalk.subscription.entity.BillingKey;
import com.peachfive.peachtalk.subscription.entity.Payment;
import com.peachfive.peachtalk.subscription.entity.PaymentCustomer;
import com.peachfive.peachtalk.subscription.entity.Subscription;
import com.peachfive.peachtalk.subscription.repository.AutoRenewalRepository;
import com.peachfive.peachtalk.subscription.repository.BillingKeyRepository;
import com.peachfive.peachtalk.subscription.repository.PaymentCustomerRepository;
import com.peachfive.peachtalk.subscription.repository.PaymentRepository;
import com.peachfive.peachtalk.subscription.repository.SubscriptionRepository;
import com.peachfive.peachtalk.subscription.service.SubscriptionCancelService;
import com.peachfive.peachtalk.subscription.service.SubscriptionService;
import com.peachfive.peachtalk.user.entity.Member;
import com.peachfive.peachtalk.user.repository.MemberRepository;
import jakarta.persistence.EntityManager;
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

// SUB-5 구독 해지. 해지 예약 후 만료일까지 유료 플랜이 유지되는지, 막아야 하는 경우(계약 없음·이미 해지)를 확인한다
// @Transactional: 테스트마다 끝나면 롤백된다
@SpringBootTest
@Transactional
class SubscriptionCancelServiceTest {

    private static final OffsetDateTime NOW = OffsetDateTime.now(ZoneOffset.UTC).truncatedTo(ChronoUnit.MICROS);

    @Autowired private SubscriptionCancelService subscriptionCancelService;
    @Autowired private SubscriptionService subscriptionService;
    @Autowired private MemberRepository memberRepository;
    @Autowired private PaymentCustomerRepository paymentCustomerRepository;
    @Autowired private SubscriptionRepository subscriptionRepository;
    @Autowired private PaymentRepository paymentRepository;
    @Autowired private BillingKeyRepository billingKeyRepository;
    @Autowired private AutoRenewalRepository autoRenewalRepository;
    @Autowired private EntityManager entityManager;

    private Long memberId;

    @BeforeEach
    void setUp() {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        memberId = memberRepository.saveAndFlush(new Member("cancel-" + suffix + "@example.com", "hashed",
                "x" + suffix, LocalDate.of(2001, 3, 14), null)).getId();
        subscriptionRepository.saveAndFlush(Subscription.free(memberId));
        paymentCustomerRepository.saveAndFlush(PaymentCustomer.issue(memberId));
    }

    // PRO 결제 기간 + 카드 + 자동 갱신 계약(ACTIVE)
    private AutoRenewal subscribePro(OffsetDateTime start, OffsetDateTime end) {
        Payment payment = paymentRepository.saveAndFlush(new Payment(memberId,
                "ord_" + UUID.randomUUID().toString().replace("-", ""), "FAKE", "PRO", 4900));
        subscriptionRepository.saveAndFlush(Subscription.paid(memberId, "PRO", payment.getId(), start, end));
        BillingKey card = billingKeyRepository.saveAndFlush(new BillingKey(memberId,
                "test-billing-key-" + UUID.randomUUID(), "신한", "53651011****333*"));
        return autoRenewalRepository.saveAndFlush(AutoRenewal.start(memberId, "PRO", card.getId(), start, end));
    }

    private AutoRenewal reload(AutoRenewal contract) {
        entityManager.flush();
        entityManager.clear();
        return autoRenewalRepository.findById(contract.getId()).orElseThrow();
    }

    private static void assertError(Runnable call, ErrorCode code) {
        assertThatThrownBy(call::run)
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(code);
    }

    // ── 해지 성공 ─────────────────────────────────

    @Test
    void cancel_keepsPlanUntilExpiry_butStopsRenewal() {
        OffsetDateTime start = NOW.minusDays(3);
        OffsetDateTime end = start.plusMonths(1);
        AutoRenewal contract = subscribePro(start, end);
        OffsetDateTime before = OffsetDateTime.now();

        MySubscriptionResponse me = subscriptionCancelService.cancel(memberId);

        assertThat(me.planCode()).isEqualTo("PRO");
        assertThat(me.status()).isEqualTo("CANCEL_SCHEDULED");
        assertThat(me.autoRenew()).isFalse();
        assertThat(me.nextBillingAt()).isNull();
        assertThat(me.expiresAt()).isAtSameInstantAs(end);
        assertThat(me.card()).isNotNull();   // 카드는 지우지 않는다

        AutoRenewal saved = reload(contract);
        assertThat(saved.getStatus()).isEqualTo(AutoRenewalStatus.CANCEL_SCHEDULED);
        assertThat(saved.getCanceledAt()).isAfterOrEqualTo(before.truncatedTo(ChronoUnit.MICROS));
        assertThat(saved.getCurrentPeriodEnd()).isAtSameInstantAs(end);
        assertThat(billingKeyRepository.findAllByMemberIdOrderByIdDesc(memberId)).hasSize(1);

        // 만료일까지는 유료 플랜
        assertThat(subscriptionService.getCurrentPlanCode(memberId)).isEqualTo("PRO");
    }

    @Test
    void cancel_afterPeriodEnded_beforeRenewal_isAllowed() {
        // 기간은 끝났는데 스케줄러가 아직 갱신 결제를 안 한 잠깐 동안 → 다음 결제를 막는다
        AutoRenewal contract = subscribePro(NOW.minusMonths(1).minusMinutes(5), NOW.minusMinutes(5));

        MySubscriptionResponse me = subscriptionCancelService.cancel(memberId);

        assertThat(me.planCode()).isEqualTo("FREE");
        assertThat(me.status()).isEqualTo("CANCEL_SCHEDULED");
        assertThat(me.nextBillingAt()).isNull();
        assertThat(reload(contract).getStatus()).isEqualTo(AutoRenewalStatus.CANCEL_SCHEDULED);
    }

    // ── 막는 경우 (409) ─────────────────────────────

    @Test
    void alreadyCanceled_is409() {
        subscribePro(NOW.minusDays(3), NOW.minusDays(3).plusMonths(1));
        subscriptionCancelService.cancel(memberId);

        assertError(() -> subscriptionCancelService.cancel(memberId), ErrorCode.ALREADY_CANCELED);
    }

    @Test
    void noContract_is409() {
        assertError(() -> subscriptionCancelService.cancel(memberId), ErrorCode.NO_PAID_SUBSCRIPTION);
    }

    @Test
    void onlyEndedContract_is409() {
        AutoRenewal contract = subscribePro(NOW.minusMonths(2), NOW.minusMonths(1));
        contract.end(AutoRenewalEndType.EXPIRED, NOW.minusMonths(1));
        autoRenewalRepository.saveAndFlush(contract);

        assertError(() -> subscriptionCancelService.cancel(memberId), ErrorCode.NO_PAID_SUBSCRIPTION);
    }

    @Test
    void memberWhoNeverPaid_is409() {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        Long newcomer = memberRepository.saveAndFlush(new Member("cancel-" + suffix + "@example.com", "hashed",
                "y" + suffix, LocalDate.of(2001, 3, 14), null)).getId();

        assertError(() -> subscriptionCancelService.cancel(newcomer), ErrorCode.NO_PAID_SUBSCRIPTION);
    }

    @Test
    void otherMembersContract_isNotCanceled() {
        AutoRenewal mine = subscribePro(NOW.minusDays(3), NOW.minusDays(3).plusMonths(1));
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        Long other = memberRepository.saveAndFlush(new Member("cancel-" + suffix + "@example.com", "hashed",
                "z" + suffix, LocalDate.of(2001, 3, 14), null)).getId();
        paymentCustomerRepository.saveAndFlush(PaymentCustomer.issue(other));

        assertError(() -> subscriptionCancelService.cancel(other), ErrorCode.NO_PAID_SUBSCRIPTION);
        assertThat(reload(mine).getStatus()).isEqualTo(AutoRenewalStatus.ACTIVE);
    }
}
