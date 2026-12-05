package com.peachfive.peachtalk.subscription;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.peachfive.peachtalk.subscription.entity.DailyUsage;
import com.peachfive.peachtalk.subscription.entity.DailyUsageId;
import com.peachfive.peachtalk.subscription.entity.LimitType;
import com.peachfive.peachtalk.subscription.entity.Payment;
import com.peachfive.peachtalk.subscription.entity.Plan;
import com.peachfive.peachtalk.subscription.entity.PlanLimitId;
import com.peachfive.peachtalk.subscription.entity.Subscription;
import com.peachfive.peachtalk.subscription.entity.UsageType;
import com.peachfive.peachtalk.subscription.repository.DailyUsageRepository;
import com.peachfive.peachtalk.subscription.repository.PaymentRepository;
import com.peachfive.peachtalk.subscription.repository.PlanLimitRepository;
import com.peachfive.peachtalk.subscription.repository.PlanRepository;
import com.peachfive.peachtalk.subscription.repository.SubscriptionRepository;
import com.peachfive.peachtalk.user.entity.Member;
import com.peachfive.peachtalk.user.repository.MemberRepository;
import jakarta.persistence.EntityManager;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.transaction.annotation.Transactional;

// 로컬 DB(Flyway V1~V4 적용)에 붙여서 엔티티 매핑과 DB 제약을 확인한다
// @Transactional: 테스트마다 끝나면 롤백하므로 DB에 데이터가 남지 않는다
@SpringBootTest
@Transactional
class SubscriptionRepositoryTest {

    @Autowired private MemberRepository memberRepository;
    @Autowired private PlanRepository planRepository;
    @Autowired private PlanLimitRepository planLimitRepository;
    @Autowired private SubscriptionRepository subscriptionRepository;
    @Autowired private DailyUsageRepository dailyUsageRepository;
    @Autowired private PaymentRepository paymentRepository;
    @Autowired private EntityManager entityManager;

    // 이메일·닉네임이 기존 데이터와 겹치지 않는 테스트 회원
    private Long newMemberId() {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        Member member = new Member("test-" + suffix + "@example.com", "hashed-password",
                "t" + suffix, LocalDate.of(2001, 3, 14), null);
        return memberRepository.saveAndFlush(member).getId();
    }

    private Payment newPayment(Long memberId) {
        String orderId = "order-" + UUID.randomUUID();
        return paymentRepository.saveAndFlush(new Payment(memberId, orderId, "TOSS", "PRO", 4900));
    }

    @Test
    void seededPlans_areListed_byPriceAscending() {
        List<Plan> plans = planRepository.findAllByActiveTrueOrderByMonthlyPriceAsc();

        assertThat(plans).extracting(Plan::getCode).containsExactly("FREE", "PRO", "MAX");
    }

    @Test
    void planOnSale_isFound_butMissingOrStoppedPlanIsNot() {
        assertThat(planRepository.findByCodeAndActiveTrue("PRO")).get()
                .extracting(Plan::getMonthlyPrice).isEqualTo(4900);
        assertThat(planRepository.findByCodeAndActiveTrue("NOPE")).isEmpty();

        // 판매 중지 (테스트 끝나면 롤백)
        entityManager.createNativeQuery("UPDATE plans SET active = false WHERE code = 'MAX'").executeUpdate();
        entityManager.clear();

        assertThat(planRepository.findByCodeAndActiveTrue("MAX")).isEmpty();
    }

    @Test
    void seededPlanLimit_isFound_byCompositeKey() {
        var limit = planLimitRepository.findById(new PlanLimitId("FREE", LimitType.CHAT_DAILY));

        assertThat(limit).isPresent();
        assertThat(limit.get().getLimitValue()).isEqualTo(20);
    }

    @Test
    void freeSubscription_isSaved() {
        Long memberId = newMemberId();

        Subscription saved = subscriptionRepository.saveAndFlush(Subscription.free(memberId));

        assertThat(saved.getId()).isNotNull();
        assertThat(saved.isFree()).isTrue();
        assertThat(saved.getExpiresAt()).isNull();
    }

    @Test
    void secondFreeSubscription_forSameMember_fails() {
        Long memberId = newMemberId();
        subscriptionRepository.saveAndFlush(Subscription.free(memberId));

        // 회원당 Free 구독은 하나 (ux_subscriptions_free_per_member)
        assertThatThrownBy(() -> subscriptionRepository.saveAndFlush(Subscription.free(memberId)))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void activePaidSubscription_isFound_andExpiredOneIsNot() {
        Long memberId = newMemberId();
        OffsetDateTime now = OffsetDateTime.now();
        subscriptionRepository.saveAndFlush(Subscription.free(memberId));
        subscriptionRepository.saveAndFlush(Subscription.paid(memberId, "PRO",
                newPayment(memberId).getId(), now.minusMonths(2), now.minusMonths(1)));   // 만료됨
        Subscription active = subscriptionRepository.saveAndFlush(Subscription.paid(memberId, "MAX",
                newPayment(memberId).getId(), now.minusDays(1), now.plusDays(29)));       // 유효

        var current = subscriptionRepository
                .findFirstByMemberIdAndPlanCodeNotAndExpiresAtAfterOrderByExpiresAtDesc(
                        memberId, Subscription.FREE_PLAN_CODE, now);

        assertThat(current).isPresent();
        assertThat(current.get().getId()).isEqualTo(active.getId());
    }

    @Test
    void onlyExpiredPaidSubscription_isNotFound() {
        Long memberId = newMemberId();
        OffsetDateTime now = OffsetDateTime.now();
        subscriptionRepository.saveAndFlush(Subscription.paid(memberId, "PRO",
                newPayment(memberId).getId(), now.minusMonths(2), now.minusMonths(1)));

        var current = subscriptionRepository
                .findFirstByMemberIdAndPlanCodeNotAndExpiresAtAfterOrderByExpiresAtDesc(
                        memberId, Subscription.FREE_PLAN_CODE, now);

        assertThat(current).isEmpty();
    }

    @Test
    void dailyUsage_isSavedAndFound_byCompositeKey() {
        Long memberId = newMemberId();
        DailyUsageId id = new DailyUsageId(memberId, LocalDate.of(2026, 10, 23), UsageType.CHAT);
        DailyUsage usage = new DailyUsage(id);
        usage.increase();
        usage.increase();
        dailyUsageRepository.saveAndFlush(usage);

        var found = dailyUsageRepository.findById(id);

        assertThat(found).isPresent();
        assertThat(found.get().getUsedCount()).isEqualTo(2);
    }

    @Test
    void payment_isFound_byOrderId() {
        Long memberId = newMemberId();
        Payment payment = newPayment(memberId);

        var found = paymentRepository.findByOrderId(payment.getOrderId());

        assertThat(found).isPresent();
        assertThat(found.get().getAmount()).isEqualTo(4900);
    }

    @Test
    void duplicateOrderId_fails() {
        Long memberId = newMemberId();
        String orderId = "order-" + UUID.randomUUID();
        paymentRepository.saveAndFlush(new Payment(memberId, orderId, "TOSS", "PRO", 4900));

        // 같은 주문번호는 한 번만 (ux_payments_order_id)
        assertThatThrownBy(() -> paymentRepository.saveAndFlush(
                new Payment(memberId, orderId, "TOSS", "PRO", 4900)))
                .isInstanceOf(DataIntegrityViolationException.class);
    }
}
