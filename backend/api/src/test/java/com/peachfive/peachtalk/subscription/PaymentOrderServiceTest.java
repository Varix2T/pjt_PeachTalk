package com.peachfive.peachtalk.subscription;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.peachfive.peachtalk.common.config.ClockConfig;
import com.peachfive.peachtalk.common.exception.BusinessException;
import com.peachfive.peachtalk.common.exception.ErrorCode;
import com.peachfive.peachtalk.subscription.dto.CreateOrderResponse;
import com.peachfive.peachtalk.subscription.entity.AutoRenewal;
import com.peachfive.peachtalk.subscription.entity.AutoRenewalEndType;
import com.peachfive.peachtalk.subscription.entity.BillingKey;
import com.peachfive.peachtalk.subscription.entity.Payment;
import com.peachfive.peachtalk.subscription.entity.PaymentCustomer;
import com.peachfive.peachtalk.subscription.entity.PaymentStatus;
import com.peachfive.peachtalk.subscription.repository.AutoRenewalRepository;
import com.peachfive.peachtalk.subscription.repository.BillingKeyRepository;
import com.peachfive.peachtalk.subscription.repository.PaymentCustomerRepository;
import com.peachfive.peachtalk.subscription.repository.PaymentRepository;
import com.peachfive.peachtalk.subscription.service.PaymentGateway;
import com.peachfive.peachtalk.subscription.service.PaymentOrderService;
import com.peachfive.peachtalk.user.entity.Member;
import com.peachfive.peachtalk.user.repository.MemberRepository;
import jakarta.persistence.EntityManager;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.annotation.Transactional;

// PAY-1 결제 주문 생성. 주문이 READY 결제로 저장되는지, 막아야 하는 경우(FREE·없는 플랜·이미 구독 중)를 확인한다
// @Transactional: 테스트마다 끝나면 롤백된다
@SpringBootTest
@Transactional
class PaymentOrderServiceTest {

    @Autowired private PaymentOrderService paymentOrderService;
    @Autowired private PaymentGateway paymentGateway;
    @Autowired private MemberRepository memberRepository;
    @Autowired private PaymentRepository paymentRepository;
    @Autowired private PaymentCustomerRepository paymentCustomerRepository;
    @Autowired private BillingKeyRepository billingKeyRepository;
    @Autowired private AutoRenewalRepository autoRenewalRepository;
    @Autowired private EntityManager entityManager;

    private Long memberId;

    @BeforeEach
    void createMember() {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        memberId = memberRepository.saveAndFlush(new Member("order-" + suffix + "@example.com", "hashed",
                "o" + suffix, LocalDate.of(2001, 3, 14), null)).getId();
    }

    private AutoRenewal liveContract() {
        BillingKey card = billingKeyRepository.saveAndFlush(
                new BillingKey(memberId, "test-billing-key-" + UUID.randomUUID(), "신한", "53651011****333*"));
        OffsetDateTime now = OffsetDateTime.now();
        return autoRenewalRepository.saveAndFlush(
                AutoRenewal.start(memberId, "PRO", card.getId(), now, now.plusMonths(1)));
    }

    private static void assertError(Runnable call, ErrorCode code) {
        assertThatThrownBy(call::run)
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(code);
    }

    // ── 정상 ─────────────────────────────────────

    @Test
    void createOrder_savesReadyPayment_withPlanPrice() {
        CreateOrderResponse order = paymentOrderService.createOrder(memberId, "PRO");

        String today = LocalDate.now(ClockConfig.KST).format(DateTimeFormatter.BASIC_ISO_DATE);
        assertThat(order.orderId()).matches("ord_" + today + "_[0-9a-f]{12}");
        assertThat(order.orderName()).isEqualTo("피치톡 Pro 1개월");
        assertThat(order.planCode()).isEqualTo("PRO");
        assertThat(order.amount()).isEqualTo(4900);

        Payment saved = paymentRepository.findByOrderId(order.orderId()).orElseThrow();
        assertThat(saved.getStatus()).isEqualTo(PaymentStatus.READY);
        assertThat(saved.getMemberId()).isEqualTo(memberId);
        assertThat(saved.getPlanCode()).isEqualTo("PRO");
        assertThat(saved.getAmount()).isEqualTo(4900);
        assertThat(saved.getProvider()).isEqualTo(paymentGateway.providerName());
        assertThat(saved.getPeriodNo()).isEqualTo(Payment.FIRST_PERIOD_NO);
        assertThat(saved.getAutoRenewalId()).isNull();
    }

    @Test
    void firstOrder_issuesCustomerKey_andNextOrderReusesIt() {
        CreateOrderResponse first = paymentOrderService.createOrder(memberId, "PRO");
        CreateOrderResponse second = paymentOrderService.createOrder(memberId, "MAX");

        assertThat(first.customerKey()).isNotBlank().isNotEqualTo(String.valueOf(memberId));
        assertThat(second.customerKey()).isEqualTo(first.customerKey());
        assertThat(second.orderId()).isNotEqualTo(first.orderId());
        assertThat(second.orderName()).isEqualTo("피치톡 Max 1개월");
        assertThat(second.amount()).isEqualTo(9900);
        assertThat(paymentCustomerRepository.findById(memberId).orElseThrow().getCustomerKey())
                .isEqualTo(first.customerKey());
    }

    @Test
    void existingCustomerKey_isKept() {
        paymentCustomerRepository.saveAndFlush(new PaymentCustomer(memberId, "cus-existing-" + memberId));

        CreateOrderResponse order = paymentOrderService.createOrder(memberId, "PRO");

        assertThat(order.customerKey()).isEqualTo("cus-existing-" + memberId);
    }

    @Test
    void endedContract_canOrderAgain() {
        AutoRenewal ended = liveContract();
        ended.end(AutoRenewalEndType.EXPIRED, OffsetDateTime.now());
        autoRenewalRepository.saveAndFlush(ended);

        assertThat(paymentOrderService.createOrder(memberId, "PRO").orderId()).isNotBlank();
    }

    // ── 막는 경우 ─────────────────────────────────

    @Test
    void freePlan_is400() {
        assertThatThrownBy(() -> paymentOrderService.createOrder(memberId, "FREE"))
                .isInstanceOf(BusinessException.class)
                .hasMessage("Free 플랜은 결제할 수 없습니다.")
                .extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(ErrorCode.VALIDATION_FAILED);
    }

    @Test
    void unknownPlan_is404() {
        assertError(() -> paymentOrderService.createOrder(memberId, "NOPE"), ErrorCode.PLAN_NOT_FOUND);
    }

    @Test
    void stoppedPlan_is404() {
        entityManager.createNativeQuery("UPDATE plans SET active = false WHERE code = 'MAX'").executeUpdate();
        entityManager.clear();

        assertError(() -> paymentOrderService.createOrder(memberId, "MAX"), ErrorCode.PLAN_NOT_FOUND);
    }

    @Test
    void activeContract_is409() {
        liveContract();

        assertError(() -> paymentOrderService.createOrder(memberId, "MAX"), ErrorCode.ALREADY_SUBSCRIBED);
    }

    @Test
    void cancelScheduledContract_is409() {
        AutoRenewal contract = liveContract();
        contract.cancel(OffsetDateTime.now());
        autoRenewalRepository.saveAndFlush(contract);

        assertError(() -> paymentOrderService.createOrder(memberId, "PRO"), ErrorCode.ALREADY_SUBSCRIBED);
    }

    @Test
    void rejectedOrder_leavesNothingBehind() {
        assertError(() -> paymentOrderService.createOrder(memberId, "NOPE"), ErrorCode.PLAN_NOT_FOUND);

        assertThat(paymentCustomerRepository.findById(memberId)).isEmpty();
    }
}
