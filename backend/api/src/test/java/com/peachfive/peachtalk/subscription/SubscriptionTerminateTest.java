package com.peachfive.peachtalk.subscription;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.peachfive.peachtalk.common.exception.BusinessException;
import com.peachfive.peachtalk.common.exception.ErrorCode;
import com.peachfive.peachtalk.common.security.JwtProvider;
import com.peachfive.peachtalk.subscription.dto.ApprovedPayment;
import com.peachfive.peachtalk.subscription.dto.BillingPaymentRequest;
import com.peachfive.peachtalk.subscription.dto.IssuedCard;
import com.peachfive.peachtalk.subscription.dto.TerminateResponse;
import com.peachfive.peachtalk.subscription.entity.AutoRenewal;
import com.peachfive.peachtalk.subscription.entity.AutoRenewalEndType;
import com.peachfive.peachtalk.subscription.entity.AutoRenewalStatus;
import com.peachfive.peachtalk.subscription.entity.BillingKey;
import com.peachfive.peachtalk.subscription.entity.Payment;
import com.peachfive.peachtalk.subscription.entity.PaymentCustomer;
import com.peachfive.peachtalk.subscription.entity.PaymentRefund;
import com.peachfive.peachtalk.subscription.entity.PaymentRefundStatus;
import com.peachfive.peachtalk.subscription.entity.Subscription;
import com.peachfive.peachtalk.subscription.exception.PaymentGatewayUnavailableException;
import com.peachfive.peachtalk.subscription.repository.AutoRenewalRepository;
import com.peachfive.peachtalk.subscription.repository.BillingKeyRepository;
import com.peachfive.peachtalk.subscription.repository.PaymentCustomerRepository;
import com.peachfive.peachtalk.subscription.repository.PaymentRefundRepository;
import com.peachfive.peachtalk.subscription.repository.PaymentRepository;
import com.peachfive.peachtalk.subscription.repository.SubscriptionRepository;
import com.peachfive.peachtalk.subscription.service.FakePaymentGateway;
import com.peachfive.peachtalk.subscription.service.FakePaymentGateway.NextCall;
import com.peachfive.peachtalk.subscription.service.RefundCalculator;
import com.peachfive.peachtalk.subscription.service.SubscriptionPeriods;
import com.peachfive.peachtalk.subscription.service.SubscriptionService;
import com.peachfive.peachtalk.subscription.service.SubscriptionTerminateService;
import com.peachfive.peachtalk.user.entity.Member;
import com.peachfive.peachtalk.user.repository.MemberRepository;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpHeaders;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

// 즉시 해지(SUB-6, S15P31C109-385): 단계별 커밋·가짜 결제 채널 결과·동시 요청·API 응답 모양
// 1·3단계가 각자 커밋되는 흐름을 봐야 해서 @Transactional(롤백)을 쓰지 않고 끝나면 직접 지운다
@SpringBootTest
@AutoConfigureMockMvc
class SubscriptionTerminateTest {

    private static final int PRO_PRICE = 4900;

    @Autowired private SubscriptionTerminateService terminateService;
    @Autowired private SubscriptionService subscriptionService;
    @Autowired private FakePaymentGateway fakeGateway;
    @Autowired private MockMvc mockMvc;
    @Autowired private JwtProvider jwtProvider;
    @Autowired private MemberRepository memberRepository;
    @Autowired private PaymentCustomerRepository paymentCustomerRepository;
    @Autowired private SubscriptionRepository subscriptionRepository;
    @Autowired private PaymentRepository paymentRepository;
    @Autowired private BillingKeyRepository billingKeyRepository;
    @Autowired private AutoRenewalRepository autoRenewalRepository;
    @Autowired private PaymentRefundRepository paymentRefundRepository;
    @Autowired private JdbcTemplate jdbcTemplate;

    private Member member;
    private PaymentCustomer customer;

    @BeforeEach
    void setUp() {
        fakeGateway.reset();
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        member = memberRepository.saveAndFlush(new Member("terminate-" + suffix + "@example.com", "hashed",
                "x" + suffix, LocalDate.of(2001, 3, 14), null));
        subscriptionRepository.saveAndFlush(Subscription.free(member.getId()));
        customer = paymentCustomerRepository.saveAndFlush(PaymentCustomer.issue(member.getId()));
    }

    // 외래 키 순서대로 지운다 (환불 → 이용 기간 → 결제 → 계약 → 카드 → customerKey → 회원)
    @AfterEach
    void cleanUp() {
        Long id = member.getId();
        jdbcTemplate.update("DELETE FROM payment_refunds WHERE member_id = ?", id);
        jdbcTemplate.update("DELETE FROM subscriptions WHERE member_id = ?", id);
        jdbcTemplate.update("DELETE FROM payments WHERE member_id = ?", id);
        jdbcTemplate.update("DELETE FROM auto_renewals WHERE member_id = ?", id);
        jdbcTemplate.update("DELETE FROM billing_keys WHERE member_id = ?", id);
        jdbcTemplate.update("DELETE FROM payment_customers WHERE member_id = ?", id);
        jdbcTemplate.update("DELETE FROM members WHERE id = ?", id);
        fakeGateway.reset();
    }

    // ===== 도우미 =====

    private record Given(AutoRenewal contract, Payment payment, Subscription period) {
    }

    // 가짜 채널에서 실제로 결제한 Pro 계약 (첫 결제 승인 + 이용 기간). 기간은 구독 시작과 같은 계산
    private Given subscribePro(OffsetDateTime paidAt) {
        IssuedCard issued = fakeGateway.issueBillingKey(customer.getCustomerKey(), "auth_test");
        BillingKey card = billingKeyRepository.saveAndFlush(new BillingKey(member.getId(), issued.billingKey(),
                issued.cardCompany(), issued.cardMaskedNumber()));
        String orderId = "ord_" + UUID.randomUUID().toString().replace("-", "");
        ApprovedPayment approved = fakeGateway.payWithBillingKey(new BillingPaymentRequest(issued.billingKey(),
                customer.getCustomerKey(), orderId, "피치톡 Pro 1개월", PRO_PRICE));

        OffsetDateTime start = SubscriptionPeriods.startOfPaidDay(paidAt);
        OffsetDateTime end = SubscriptionPeriods.oneMonthAfter(start);
        AutoRenewal contract = autoRenewalRepository.saveAndFlush(
                AutoRenewal.start(member.getId(), "PRO", card.getId(), start, end));
        Payment payment = paymentRepository.saveAndFlush(new Payment(member.getId(), orderId,
                FakePaymentGateway.PROVIDER_NAME, "PRO", PRO_PRICE));
        payment.approve(approved.providerPaymentKey(), paidAt, contract.getId(),
                approved.cardCompany(), approved.cardMaskedNumber());
        paymentRepository.saveAndFlush(payment);
        Subscription period = subscriptionRepository.saveAndFlush(
                Subscription.paid(member.getId(), "PRO", payment.getId(), start, end));
        return new Given(contract, payment, period);
    }

    private static RefundCalculator.Quote expectedQuote(Given given) {
        return RefundCalculator.quote(PRO_PRICE, given.period().getStartedAt(), given.period().getExpiresAt(),
                OffsetDateTime.now());
    }

    private AutoRenewal reload(AutoRenewal contract) {
        return autoRenewalRepository.findById(contract.getId()).orElseThrow();
    }

    private List<PaymentRefund> refunds() {
        return paymentRefundRepository.findAll().stream()
                .filter(r -> r.getMemberId().equals(member.getId()))
                .toList();
    }

    // ===== 서비스 =====

    @Test
    void terminate_midPeriod_endsNow_andRefundsRemainingDays() {
        Given given = subscribePro(OffsetDateTime.now().minusDays(10));
        RefundCalculator.Quote expected = expectedQuote(given);
        OffsetDateTime before = OffsetDateTime.now();

        TerminateResponse response = terminateService.terminate(member.getId());

        // 응답: 바로 FREE, 환불 완료
        assertThat(response.subscription().planCode()).isEqualTo("FREE");
        assertThat(response.subscription().status()).isNull();
        assertThat(response.refund().amount()).isEqualTo(expected.refundAmount()).isPositive();
        assertThat(response.refund().status()).isEqualTo(PaymentRefundStatus.DONE);
        // 계약: 즉시 해지로 종료
        AutoRenewal contract = reload(given.contract());
        assertThat(contract.getStatus()).isEqualTo(AutoRenewalStatus.ENDED);
        assertThat(contract.getEndType()).isEqualTo(AutoRenewalEndType.TERMINATED);
        // 이용 기간: 끝이 해지 시각으로 당겨짐 → 현재 플랜 FREE
        Subscription period = subscriptionRepository.findById(given.period().getId()).orElseThrow();
        assertThat(period.getExpiresAt()).isAfterOrEqualTo(before).isBefore(given.period().getExpiresAt());
        assertThat(subscriptionService.getCurrentPlanCode(member.getId())).isEqualTo("FREE");
        // 환불 기록: 계산 근거·원래 기간 끝·토스 거래 키
        PaymentRefund refund = paymentRefundRepository.findById(response.refund().refundId()).orElseThrow();
        assertThat(refund.getPaymentId()).isEqualTo(given.payment().getId());
        assertThat(refund.getRemainingDays()).isEqualTo(expected.remainingDays());
        assertThat(refund.getTotalDays()).isEqualTo(expected.totalDays());
        assertThat(refund.getPeriodEnd().toInstant()).isEqualTo(given.period().getExpiresAt().toInstant());
        assertThat(refund.getProviderTransactionKey()).startsWith("fake_tx_");
        // 채널: 그 금액만 부분 취소
        assertThat(fakeGateway.canceledAmount(given.payment().getProviderPaymentKey())).isEqualTo(expected.refundAmount());
        // 카드는 남는다 (다른 플랜을 저장 카드로 바로 시작할 수 있게)
        assertThat(billingKeyRepository.findById(given.contract().getBillingKeyId())).isPresent();
    }

    @Test
    void terminate_cancelScheduledContract_alsoEndsAndRefunds() {
        Given given = subscribePro(OffsetDateTime.now().minusDays(5));
        AutoRenewal contract = reload(given.contract());
        contract.cancel(OffsetDateTime.now().minusDays(1));
        autoRenewalRepository.saveAndFlush(contract);

        TerminateResponse response = terminateService.terminate(member.getId());

        assertThat(response.refund().status()).isEqualTo(PaymentRefundStatus.DONE);
        assertThat(reload(given.contract()).getEndType()).isEqualTo(AutoRenewalEndType.TERMINATED);
    }

    @Test
    void terminate_tossUnavailable_contractEnded_refundStaysRequested() {
        Given given = subscribePro(OffsetDateTime.now().minusDays(10));
        fakeGateway.nextCall(NextCall.UNAVAILABLE);

        TerminateResponse response = terminateService.terminate(member.getId());

        assertThat(response.refund().status()).isEqualTo(PaymentRefundStatus.REQUESTED);
        assertThat(response.subscription().planCode()).isEqualTo("FREE");
        assertThat(reload(given.contract()).getStatus()).isEqualTo(AutoRenewalStatus.ENDED);
        assertThat(refunds()).singleElement().satisfies(r -> {
            assertThat(r.getStatus()).isEqualTo(PaymentRefundStatus.REQUESTED);
            assertThat(r.getCompletedAt()).isNull();
        });
        assertThat(fakeGateway.canceledAmount(given.payment().getProviderPaymentKey())).isZero();
    }

    @Test
    void terminate_tossDoneButResponseLost_staysRequested_forRecoveryWithSameKey() {
        Given given = subscribePro(OffsetDateTime.now().minusDays(10));
        fakeGateway.nextCall(NextCall.APPROVE_BUT_UNAVAILABLE);

        TerminateResponse response = terminateService.terminate(member.getId());

        assertThat(response.refund().status()).isEqualTo(PaymentRefundStatus.REQUESTED);
        // 채널에서는 이미 취소됐다. 같은 멱등키로 다시 요청하면 같은 결과가 오므로 복구(386)가 두 번 환불하지 않는다
        assertThat(fakeGateway.canceledAmount(given.payment().getProviderPaymentKey()))
                .isEqualTo(response.refund().amount());
    }

    @Test
    void terminate_tossRejected_refundFailedWithReason() {
        Given given = subscribePro(OffsetDateTime.now().minusDays(10));
        fakeGateway.nextCall(NextCall.DECLINE);

        TerminateResponse response = terminateService.terminate(member.getId());

        assertThat(response.refund().status()).isEqualTo(PaymentRefundStatus.FAILED);
        assertThat(reload(given.contract()).getStatus()).isEqualTo(AutoRenewalStatus.ENDED);
        assertThat(refunds()).singleElement().satisfies(r -> {
            assertThat(r.getFailureCode()).isEqualTo("NOT_CANCELABLE_PAYMENT");
            assertThat(r.getCompletedAt()).isNotNull();
        });
    }

    @Test
    void terminate_waitingForRenewal_endsWithoutRefund_andNoTossCall() {
        // 기간이 끝났는데 갱신이 아직 반영되지 않은 ACTIVE 계약 (299)
        Given given = subscribePro(OffsetDateTime.now().minusMonths(1).minusDays(2));
        fakeGateway.nextCall(NextCall.UNAVAILABLE);   // 토스를 부르면 이 설정이 소비된다

        TerminateResponse response = terminateService.terminate(member.getId());

        assertThat(response.refund()).isNull();
        assertThat(reload(given.contract()).getEndType()).isEqualTo(AutoRenewalEndType.TERMINATED);
        assertThat(refunds()).isEmpty();
        // 이미 끝난 기간은 그대로
        assertThat(subscriptionRepository.findById(given.period().getId()).orElseThrow().getExpiresAt().toInstant())
                .isEqualTo(given.period().getExpiresAt().toInstant());
        // 설정이 남아 있다 = 토스를 부르지 않았다 (UNAVAILABLE이 다음 호출에 적용됨)
        assertThatThrownBy(() -> fakeGateway.findPaymentByOrderId(given.payment().getOrderId()))
                .isInstanceOf(PaymentGatewayUnavailableException.class);
    }

    @Test
    void terminate_whileRenewalPaymentReady_is409_andChangesNothing() {
        Given given = subscribePro(OffsetDateTime.now().minusDays(10));
        paymentRepository.saveAndFlush(Payment.renewal(member.getId(), "renew-" + UUID.randomUUID(),
                FakePaymentGateway.PROVIDER_NAME, "PRO", PRO_PRICE, given.contract().getId(), 2, OffsetDateTime.now()));

        assertThatThrownBy(() -> terminateService.terminate(member.getId()))
                .isInstanceOfSatisfying(BusinessException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.RENEWAL_PAYMENT_IN_PROGRESS));
        assertThat(reload(given.contract()).getStatus()).isEqualTo(AutoRenewalStatus.ACTIVE);
        assertThat(refunds()).isEmpty();
        assertThat(subscriptionService.getCurrentPlanCode(member.getId())).isEqualTo("PRO");
    }

    @Test
    void terminate_twice_secondIs409NoPaidSubscription() {
        subscribePro(OffsetDateTime.now().minusDays(10));
        terminateService.terminate(member.getId());

        assertThatThrownBy(() -> terminateService.terminate(member.getId()))
                .isInstanceOfSatisfying(BusinessException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.NO_PAID_SUBSCRIPTION));
        assertThat(refunds()).hasSize(1);
    }

    @Test
    void terminate_withoutContract_is409NoPaidSubscription() {
        assertThatThrownBy(() -> terminateService.terminate(member.getId()))
                .isInstanceOfSatisfying(BusinessException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.NO_PAID_SUBSCRIPTION));
    }

    // 해지 버튼 연타: 회원 행 잠금으로 하나씩 → 하나만 해지·환불, 다른 하나는 409
    @RepeatedTest(3)
    void terminateTwiceAtOnce_refundsOnce() throws Exception {
        Given given = subscribePro(OffsetDateTime.now().minusDays(10));
        CountDownLatch go = new CountDownLatch(1);
        List<CompletableFuture<Object>> calls = List.of(terminateAfter(go), terminateAfter(go));
        go.countDown();
        CompletableFuture.allOf(calls.toArray(CompletableFuture[]::new)).get(30, TimeUnit.SECONDS);

        List<Object> results = calls.stream().map(CompletableFuture::join).toList();
        assertThat(results).filteredOn(TerminateResponse.class::isInstance).hasSize(1);
        assertThat(results).filteredOn(r -> r instanceof BusinessException e
                && e.getErrorCode() == ErrorCode.NO_PAID_SUBSCRIPTION).hasSize(1);
        assertThat(refunds()).hasSize(1);
        assertThat(fakeGateway.canceledAmount(given.payment().getProviderPaymentKey()))
                .isEqualTo(refunds().get(0).getAmount());
    }

    private CompletableFuture<Object> terminateAfter(CountDownLatch go) {
        return CompletableFuture.supplyAsync(() -> {
            try {
                go.await(5, TimeUnit.SECONDS);
                return terminateService.terminate(member.getId());
            } catch (Exception e) {
                return e;
            }
        });
    }

    // ===== API (POST /api/subscriptions/me/terminate) =====

    private String token() {
        return jwtProvider.createAccessToken(member.getId(), member.getRole().name());
    }

    private ResultActions terminateApi() throws Exception {
        return mockMvc.perform(post("/subscriptions/me/terminate").header(HttpHeaders.AUTHORIZATION, "Bearer " + token()));
    }

    @Test
    void api_returnsFreeSubscriptionAndRefund() throws Exception {
        subscribePro(OffsetDateTime.now().minusDays(10));

        terminateApi()
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.subscription.planCode").value("FREE"))
                .andExpect(jsonPath("$.subscription.autoRenew").value(false))
                .andExpect(jsonPath("$.refund.refundId").isNumber())
                .andExpect(jsonPath("$.refund.amount").isNumber())
                .andExpect(jsonPath("$.refund.status").value("DONE"));
    }

    @Test
    void api_waitingForRenewal_refundIsNull() throws Exception {
        subscribePro(OffsetDateTime.now().minusMonths(1).minusDays(2));

        terminateApi()
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.subscription.planCode").value("FREE"))
                .andExpect(jsonPath("$.refund").isEmpty());
    }

    @Test
    void api_withoutContract_is409() throws Exception {
        terminateApi()
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("NO_PAID_SUBSCRIPTION"));
    }

    @Test
    void api_whileRenewalPaymentReady_is409() throws Exception {
        Given given = subscribePro(OffsetDateTime.now().minusDays(10));
        paymentRepository.saveAndFlush(Payment.renewal(member.getId(), "renew-" + UUID.randomUUID(),
                FakePaymentGateway.PROVIDER_NAME, "PRO", PRO_PRICE, given.contract().getId(), 2, OffsetDateTime.now()));

        terminateApi()
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("RENEWAL_PAYMENT_IN_PROGRESS"));
    }

    @Test
    void api_withoutToken_is401() throws Exception {
        mockMvc.perform(post("/subscriptions/me/terminate"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("UNAUTHORIZED"));
    }

    @Test
    void api_suspendedMember_is403_andChangesNothing() throws Exception {
        Given given = subscribePro(OffsetDateTime.now().minusDays(10));
        jdbcTemplate.update("UPDATE members SET status = 'SUSPENDED' WHERE id = ?", member.getId());

        terminateApi()
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("MEMBER_SUSPENDED"));
        assertThat(reload(given.contract()).getStatus()).isEqualTo(AutoRenewalStatus.ACTIVE);
    }
}
