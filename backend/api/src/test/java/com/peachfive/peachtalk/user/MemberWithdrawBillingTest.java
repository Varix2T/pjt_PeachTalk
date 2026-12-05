package com.peachfive.peachtalk.user;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.peachfive.peachtalk.common.exception.BusinessException;
import com.peachfive.peachtalk.common.exception.ErrorCode;
import com.peachfive.peachtalk.subscription.dto.CreateOrderResponse;
import com.peachfive.peachtalk.subscription.dto.IssuedCard;
import com.peachfive.peachtalk.subscription.dto.StartSubscriptionRequest;
import com.peachfive.peachtalk.subscription.entity.AutoRenewal;
import com.peachfive.peachtalk.subscription.entity.BillingKey;
import com.peachfive.peachtalk.subscription.entity.Payment;
import com.peachfive.peachtalk.subscription.entity.PaymentCustomer;
import com.peachfive.peachtalk.subscription.entity.Subscription;
import com.peachfive.peachtalk.subscription.repository.AutoRenewalRepository;
import com.peachfive.peachtalk.subscription.repository.BillingKeyRepository;
import com.peachfive.peachtalk.subscription.repository.PaymentCustomerRepository;
import com.peachfive.peachtalk.subscription.repository.PaymentRepository;
import com.peachfive.peachtalk.subscription.repository.SubscriptionRepository;
import com.peachfive.peachtalk.subscription.service.FakePaymentGateway;
import com.peachfive.peachtalk.subscription.service.FakePaymentGateway.NextCall;
import com.peachfive.peachtalk.subscription.service.PaymentOrderService;
import com.peachfive.peachtalk.subscription.service.SubscriptionStartService;
import com.peachfive.peachtalk.user.dto.WithdrawMemberRequest;
import com.peachfive.peachtalk.user.entity.Member;
import com.peachfive.peachtalk.user.repository.MemberRepository;
import com.peachfive.peachtalk.user.service.MemberService;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

// 회원 탈퇴 때 구독·결제 정리 (S15P31C109-231)
// - 트랜잭션 안: 살아 있는 자동 갱신 계약을 ENDED(WITHDRAWN)로 끝낸다
// - 커밋 후: 저장 카드(빌링키)를 토스(가짜)와 DB에서 지운다. 실패해도 탈퇴는 유지
// - 탈퇴와 구독 시작이 겹쳐도 탈퇴 회원에게 결제하지 않고, 방금 시작된 구독도 탈퇴 확인(409) 대상이 된다
// 커밋 후 정리를 봐야 해서 @Transactional(롤백)을 쓰지 않고 끝나면 직접 지운다
@SpringBootTest
class MemberWithdrawBillingTest {

    private static final String PASSWORD = "peach1234";

    @Autowired private MemberService memberService;
    @Autowired private SubscriptionStartService subscriptionStartService;
    @Autowired private PaymentOrderService paymentOrderService;
    @Autowired private FakePaymentGateway fakeGateway;
    @Autowired private MemberRepository memberRepository;
    @Autowired private PaymentCustomerRepository paymentCustomerRepository;
    @Autowired private SubscriptionRepository subscriptionRepository;
    @Autowired private PaymentRepository paymentRepository;
    @Autowired private BillingKeyRepository billingKeyRepository;
    @Autowired private AutoRenewalRepository autoRenewalRepository;
    @Autowired private PasswordEncoder passwordEncoder;
    @Autowired private JdbcTemplate jdbcTemplate;
    @Autowired private PlatformTransactionManager transactionManager;

    private Long memberId;

    @BeforeEach
    void setUp() {
        fakeGateway.reset();
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        memberId = memberRepository.saveAndFlush(new Member("wdbill-" + suffix + "@example.com",
                passwordEncoder.encode(PASSWORD), "b" + suffix, LocalDate.of(2001, 3, 14), null)).getId();
        subscriptionRepository.saveAndFlush(Subscription.free(memberId));
    }

    // 외래 키 순서대로 지운다 (이용 기간 → 결제 → 계약 → 카드 → customerKey → 회원)
    @AfterEach
    void cleanUp() {
        jdbcTemplate.update("DELETE FROM subscriptions WHERE member_id = ?", memberId);
        jdbcTemplate.update("DELETE FROM payments WHERE member_id = ?", memberId);
        jdbcTemplate.update("DELETE FROM auto_renewals WHERE member_id = ?", memberId);
        jdbcTemplate.update("DELETE FROM billing_keys WHERE member_id = ?", memberId);
        jdbcTemplate.update("DELETE FROM payment_customers WHERE member_id = ?", memberId);
        jdbcTemplate.update("DELETE FROM members WHERE id = ?", memberId);
        fakeGateway.reset();
    }

    // ===== 도우미 =====

    private static WithdrawMemberRequest request(Boolean confirm) {
        return new WithdrawMemberRequest(PASSWORD, confirm, "서비스를 잘 쓰지 않아요");
    }

    private PaymentCustomer givenCustomer() {
        return paymentCustomerRepository.saveAndFlush(PaymentCustomer.issue(memberId));
    }

    // 가짜 결제 연결부에 빌링키를 실제로 발급받아 저장한다 → 탈퇴 후 연결부에서도 지워졌는지 볼 수 있다
    private BillingKey givenCard(PaymentCustomer customer) {
        IssuedCard issued = fakeGateway.issueBillingKey(customer.getCustomerKey(), "test-auth-key");
        return billingKeyRepository.saveAndFlush(new BillingKey(memberId, issued.billingKey(),
                issued.cardCompany(), issued.cardMaskedNumber()));
    }

    // 결제 1건 + 이용 기간 + 자동 갱신 계약(ACTIVE)
    private AutoRenewal givenPaidContract(BillingKey card) {
        OffsetDateTime start = OffsetDateTime.now().minusDays(3);
        OffsetDateTime end = start.plusMonths(1);
        savePaidPeriod(start, end);
        return autoRenewalRepository.saveAndFlush(AutoRenewal.start(memberId, "PRO", card.getId(), start, end));
    }

    private void savePaidPeriod(OffsetDateTime start, OffsetDateTime end) {
        Payment payment = paymentRepository.saveAndFlush(new Payment(memberId,
                "ord_" + UUID.randomUUID().toString().replace("-", ""), "FAKE", "PRO", 4900));
        subscriptionRepository.saveAndFlush(Subscription.paid(memberId, "PRO", payment.getId(), start, end));
    }

    private String contractColumn(String column, Long contractId) {
        return jdbcTemplate.queryForObject("SELECT " + column + " FROM auto_renewals WHERE id = ?",
                String.class, contractId);
    }

    private int count(String table) {
        Integer n = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM " + table + " WHERE member_id = ?",
                Integer.class, memberId);
        return n == null ? 0 : n;
    }

    private boolean isWithdrawn() {
        return memberRepository.findById(memberId).orElseThrow().isWithdrawn();
    }

    private static void assertErrorCode(Object result, ErrorCode expected) {
        assertThat(result).isInstanceOfSatisfying(BusinessException.class,
                e -> assertThat(e.getErrorCode()).isEqualTo(expected));
    }

    // ===== 계약 종료·카드 삭제 =====

    @Test
    void paidMember_withdraw_endsContractAsWithdrawn_andDeletesCard() {
        PaymentCustomer customer = givenCustomer();
        BillingKey card = givenCard(customer);
        AutoRenewal contract = givenPaidContract(card);

        memberService.withdraw(memberId, request(true));

        assertThat(isWithdrawn()).isTrue();
        assertThat(contractColumn("status", contract.getId())).isEqualTo("ENDED");
        assertThat(contractColumn("end_type", contract.getId())).isEqualTo("WITHDRAWN");
        assertThat(contractColumn("ended_at", contract.getId())).isNotNull();
        // 자동 갱신 대상(기간이 끝난 살아 있는 계약)에서 빠진다
        assertThat(autoRenewalRepository.findDueIds(OffsetDateTime.now().plusYears(1)))
                .doesNotContain(contract.getId());

        // 카드는 연결부와 DB에서 모두 지워지고, 끝난 계약의 카드 ID는 DB가 비운다 (ON DELETE SET NULL)
        assertThat(count("billing_keys")).isZero();
        assertThat(fakeGateway.hasBillingKey(card.getBillingKey())).isFalse();
        assertThat(contractColumn("billing_key_id", contract.getId())).isNull();
    }

    @Test
    void cancelScheduledMember_withdraw_alsoEndsContract() {
        PaymentCustomer customer = givenCustomer();
        AutoRenewal contract = givenPaidContract(givenCard(customer));
        contract.cancel(OffsetDateTime.now());
        autoRenewalRepository.saveAndFlush(contract);

        memberService.withdraw(memberId, request(true));

        assertThat(contractColumn("status", contract.getId())).isEqualTo("ENDED");
        assertThat(contractColumn("end_type", contract.getId())).isEqualTo("WITHDRAWN");
        assertThat(count("billing_keys")).isZero();
    }

    @Test
    void memberWithCardsButNoContract_withdraw_deletesAllCards() {
        // 구독을 해지·만료한 뒤 카드만 남은 회원
        PaymentCustomer customer = givenCustomer();
        BillingKey first = givenCard(customer);
        BillingKey second = givenCard(customer);

        memberService.withdraw(memberId, request(null));

        assertThat(isWithdrawn()).isTrue();
        assertThat(count("billing_keys")).isZero();
        assertThat(fakeGateway.hasBillingKey(first.getBillingKey())).isFalse();
        assertThat(fakeGateway.hasBillingKey(second.getBillingKey())).isFalse();
    }

    @Test
    void paidMember_withoutConfirm_returns409_andKeepsContractAndCard() {
        // 계약 종료를 구독 확인보다 먼저 하므로, 409면 계약 종료도 함께 롤백되어야 한다
        PaymentCustomer customer = givenCustomer();
        BillingKey card = givenCard(customer);
        AutoRenewal contract = givenPaidContract(card);

        assertThatThrownBy(() -> memberService.withdraw(memberId, request(null)))
                .isInstanceOfSatisfying(BusinessException.class, e ->
                        assertThat(e.getErrorCode()).isEqualTo(ErrorCode.ACTIVE_SUBSCRIPTION_NOT_CONFIRMED));

        assertThat(isWithdrawn()).isFalse();
        assertThat(contractColumn("status", contract.getId())).isEqualTo("ACTIVE");
        assertThat(count("billing_keys")).isEqualTo(1);
        assertThat(fakeGateway.hasBillingKey(card.getBillingKey())).isTrue();
    }

    // ===== 카드 삭제 실패 =====

    @Test
    void cardDeleteFails_withdrawalStillCommitted_andOtherCardsDeleted() {
        PaymentCustomer customer = givenCustomer();
        BillingKey older = givenCard(customer);
        BillingKey newer = givenCard(customer);
        givenPaidContract(older);
        // 카드는 최근 등록 순으로 지운다 → 첫 삭제(newer)만 통신 실패
        fakeGateway.nextCall(NextCall.UNAVAILABLE);

        memberService.withdraw(memberId, request(true));

        assertThat(isWithdrawn()).isTrue();
        assertThat(jdbcTemplate.queryForList("SELECT id FROM billing_keys WHERE member_id = ?", Long.class, memberId))
                .containsExactly(newer.getId());
        assertThat(fakeGateway.hasBillingKey(newer.getBillingKey())).isTrue();
        assertThat(fakeGateway.hasBillingKey(older.getBillingKey())).isFalse();
    }

    // ===== 구독 시작과 겹칠 때 =====

    @Test
    void startAfterWithdrawal_returns401_andChargesNothing() {
        // 컨트롤러 확인을 통과한 뒤 잠금을 기다리는 사이 탈퇴가 끝난 경우와 같다
        CreateOrderResponse order = paymentOrderService.createOrder(memberId, "PRO");
        memberService.withdraw(memberId, request(null));

        Object result;
        try {
            result = subscriptionStartService.start(memberId,
                    new StartSubscriptionRequest(order.orderId(), order.customerKey(), "test-auth-key", null));
        } catch (BusinessException e) {
            result = e;
        }

        assertErrorCode(result, ErrorCode.UNAUTHORIZED);
        assertThat(fakeGateway.findPaymentByOrderId(order.orderId())).isEmpty();   // 결제 요청이 가지 않았다
        assertThat(count("auto_renewals")).isZero();
        assertThat(count("billing_keys")).isZero();
    }

    @Test
    void withdrawWaitsForSubscriptionStartInProgress_thenAsksConfirm() throws Exception {
        givenCustomer();
        TransactionTemplate newTransaction = new TransactionTemplate(transactionManager);
        CountDownLatch locked = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);

        // 구독 시작이 회원 행을 잠그고 결제·이용 기간을 저장하는 중이라고 가정한다
        CompletableFuture<Void> startInProgress = CompletableFuture.runAsync(() ->
                newTransaction.executeWithoutResult(status -> {
                    paymentCustomerRepository.findByIdForUpdate(memberId).orElseThrow();
                    OffsetDateTime now = OffsetDateTime.now();
                    savePaidPeriod(now, now.plusMonths(1));
                    locked.countDown();
                    await(release);
                }));
        assertThat(locked.await(5, TimeUnit.SECONDS)).isTrue();

        CompletableFuture<Object> withdraw = CompletableFuture.supplyAsync(() -> {
            try {
                memberService.withdraw(memberId, request(null));
                return "withdrawn";
            } catch (RuntimeException e) {
                return e;
            }
        });
        // 탈퇴는 잠금에서 기다려야 한다 (잠금 전에 구독을 확인하면 여기서 이미 끝나 버린다)
        Thread.sleep(500);
        assertThat(withdraw).isNotDone();

        release.countDown();
        startInProgress.get(10, TimeUnit.SECONDS);

        assertErrorCode(withdraw.get(10, TimeUnit.SECONDS), ErrorCode.ACTIVE_SUBSCRIPTION_NOT_CONFIRMED);
        assertThat(isWithdrawn()).isFalse();
    }

    private static void await(CountDownLatch latch) {
        try {
            latch.await(10, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
