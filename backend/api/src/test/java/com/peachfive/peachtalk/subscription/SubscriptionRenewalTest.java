package com.peachfive.peachtalk.subscription;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.peachfive.peachtalk.common.exception.BusinessException;
import com.peachfive.peachtalk.common.exception.ErrorCode;
import com.peachfive.peachtalk.subscription.dto.IssuedCard;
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
import com.peachfive.peachtalk.subscription.service.SubscriptionCancelService;
import com.peachfive.peachtalk.subscription.service.SubscriptionPeriods;
import com.peachfive.peachtalk.subscription.service.SubscriptionRenewalService;
import com.peachfive.peachtalk.subscription.service.SubscriptionRenewalService.Outcome;
import com.peachfive.peachtalk.user.dto.WithdrawMemberRequest;
import com.peachfive.peachtalk.user.entity.Member;
import com.peachfive.peachtalk.user.repository.MemberRepository;
import com.peachfive.peachtalk.user.service.MemberService;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;

// 정기결제 자동 갱신 (S15P31C109-226)
// 기간 끝을 과거로 둔 계약을 만들고 SubscriptionRenewalService.process로 한 건씩 처리해 결과를 본다
// (renewDueContracts는 DB의 모든 대상 계약을 건드리므로 실패 격리 테스트 하나에서만 쓴다)
// 각 단계가 따로 커밋되는 흐름을 봐야 해서 @Transactional(롤백)을 쓰지 않고 끝나면 직접 지운다
@SpringBootTest
class SubscriptionRenewalTest {

    private static final String PASSWORD = "peach1234";
    private static final int PRO_PRICE = 4900;

    @Autowired private SubscriptionRenewalService renewalService;
    @Autowired private SubscriptionCancelService cancelService;
    @Autowired private MemberService memberService;
    @Autowired private FakePaymentGateway fakeGateway;
    @Autowired private MemberRepository memberRepository;
    @Autowired private PaymentCustomerRepository paymentCustomerRepository;
    @Autowired private SubscriptionRepository subscriptionRepository;
    @Autowired private PaymentRepository paymentRepository;
    @Autowired private BillingKeyRepository billingKeyRepository;
    @Autowired private AutoRenewalRepository autoRenewalRepository;
    @Autowired private PasswordEncoder passwordEncoder;
    @Autowired private JdbcTemplate jdbcTemplate;

    private final List<Long> memberIds = new ArrayList<>();
    private Long memberId;

    @BeforeEach
    void setUp() {
        fakeGateway.reset();
        memberId = givenMember();
    }

    // 외래 키 순서대로 지운다 (이용 기간 → 결제 → 계약 → 카드 → customerKey → 회원)
    @AfterEach
    void cleanUp() {
        jdbcTemplate.update("UPDATE plans SET active = true WHERE code = 'PRO'");
        for (Long id : memberIds) {
            jdbcTemplate.update("DELETE FROM subscriptions WHERE member_id = ?", id);
            jdbcTemplate.update("DELETE FROM payments WHERE member_id = ?", id);
            jdbcTemplate.update("DELETE FROM auto_renewals WHERE member_id = ?", id);
            jdbcTemplate.update("DELETE FROM billing_keys WHERE member_id = ?", id);
            jdbcTemplate.update("DELETE FROM payment_customers WHERE member_id = ?", id);
            jdbcTemplate.update("DELETE FROM members WHERE id = ?", id);
        }
        fakeGateway.reset();
    }

    // ===== 도우미 =====

    private Long givenMember() {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        Long id = memberRepository.saveAndFlush(new Member("renew-" + suffix + "@example.com",
                passwordEncoder.encode(PASSWORD), "r" + suffix, LocalDate.of(2001, 3, 14), null)).getId();
        memberIds.add(id);
        subscriptionRepository.saveAndFlush(Subscription.free(id));
        return id;
    }

    // 구매자 키 + 카드(가짜 연결부에 실제 발급) + 1회차 결제·이용 기간 + 기간이 어제 끝난 ACTIVE 계약
    private AutoRenewal givenDueContract(Long ownerId) {
        PaymentCustomer customer = paymentCustomerRepository.saveAndFlush(PaymentCustomer.issue(ownerId));
        return givenDueContract(ownerId, givenCard(ownerId, customer.getCustomerKey()));
    }

    private AutoRenewal givenDueContract(Long ownerId, BillingKey card) {
        // DB(TIMESTAMPTZ)는 마이크로초까지만 저장한다. 메모리 값도 맞춰서 저장 전후 비교가 어긋나지 않게 한다
        OffsetDateTime end = OffsetDateTime.now().minusDays(1).truncatedTo(ChronoUnit.MICROS);
        OffsetDateTime start = end.minusMonths(1);
        Payment first = paymentRepository.saveAndFlush(new Payment(ownerId,
                "ord_" + UUID.randomUUID().toString().replace("-", ""), "FAKE", "PRO", PRO_PRICE));
        subscriptionRepository.saveAndFlush(Subscription.paid(ownerId, "PRO", first.getId(), start, end));
        return autoRenewalRepository.saveAndFlush(AutoRenewal.start(ownerId, "PRO", card.getId(), start, end));
    }

    private BillingKey givenCard(Long ownerId, String customerKey) {
        IssuedCard issued = fakeGateway.issueBillingKey(customerKey, "test-auth-key");
        return billingKeyRepository.saveAndFlush(new BillingKey(ownerId, issued.billingKey(),
                issued.cardCompany(), issued.cardMaskedNumber()));
    }

    private AutoRenewal reload(AutoRenewal contract) {
        return autoRenewalRepository.findById(contract.getId()).orElseThrow();
    }

    // 계약의 갱신 결제(2회차 이상) 전부
    private List<Payment> renewalPayments(AutoRenewal contract) {
        return paymentRepository.findAll().stream()
                .filter(p -> contract.getId().equals(p.getAutoRenewalId()) && !p.isFirstPayment())
                .toList();
    }

    private Payment onlyRenewalPayment(AutoRenewal contract) {
        List<Payment> payments = renewalPayments(contract);
        assertThat(payments).hasSize(1);
        return payments.get(0);
    }

    private int paidPeriodCount(Long ownerId) {
        Integer n = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM subscriptions WHERE member_id = ? AND plan_code <> 'FREE'", Integer.class, ownerId);
        return n == null ? 0 : n;
    }

    // 갱신 승인 후: 결제 APPROVED, 이용 기간 추가(이전 기간 끝부터 한 달), 계약 2회차·기간 연장
    private void assertRenewed(AutoRenewal before) {
        OffsetDateTime newEnd = SubscriptionPeriods.oneMonthAfter(before.getCurrentPeriodEnd());

        Payment payment = onlyRenewalPayment(before);
        assertThat(payment.getStatus().name()).isEqualTo("APPROVED");
        assertThat(payment.getPeriodNo()).isEqualTo(2);
        assertThat(payment.getAmount()).isEqualTo(PRO_PRICE);
        assertThat(payment.getCardCompany()).isEqualTo(FakePaymentGateway.CARD_COMPANY);
        assertThat(fakeGateway.findPaymentByOrderId(payment.getOrderId())).isPresent();

        Subscription period = subscriptionRepository.findAll().stream()
                .filter(s -> payment.getId().equals(s.getPaymentId()))
                .findFirst().orElseThrow();
        assertThat(period.getStartedAt()).isEqualTo(before.getCurrentPeriodEnd());
        assertThat(period.getExpiresAt()).isEqualTo(newEnd);

        AutoRenewal after = reload(before);
        assertThat(after.getCurrentPeriodNo()).isEqualTo(2);
        assertThat(after.getCurrentPeriodEnd()).isEqualTo(newEnd);
        assertThat(after.isLive()).isTrue();
    }

    private void assertEndedWithoutPayment(AutoRenewal contract, String endType) {
        AutoRenewal after = reload(contract);
        assertThat(after.getStatus().name()).isEqualTo("ENDED");
        assertThat(after.getEndType().name()).isEqualTo(endType);
        assertThat(after.getEndedAt()).isNotNull();
        assertThat(after.getCurrentPeriodNo()).isEqualTo(1);
    }

    private static void assertErrorCode(Throwable error, ErrorCode expected) {
        assertThat(error).isInstanceOfSatisfying(BusinessException.class,
                e -> assertThat(e.getErrorCode()).isEqualTo(expected));
    }

    // ===== 정상 갱신 =====

    @Test
    void dueActiveContract_isChargedAndExtended() {
        AutoRenewal contract = givenDueContract(memberId);

        assertThat(renewalService.process(contract.getId())).isEqualTo(Outcome.RENEWED);

        assertRenewed(contract);
        assertThat(paidPeriodCount(memberId)).isEqualTo(2);
    }

    @Test
    void processTwice_chargesSamePeriodOnce() {
        AutoRenewal contract = givenDueContract(memberId);

        assertThat(renewalService.process(contract.getId())).isEqualTo(Outcome.RENEWED);
        // 이미 연장되어 기간이 남았으므로 아무것도 하지 않는다
        assertThat(renewalService.process(contract.getId())).isEqualTo(Outcome.SKIPPED);

        assertThat(renewalPayments(contract)).hasSize(1);
        assertThat(paidPeriodCount(memberId)).isEqualTo(2);
    }

    @Test
    void notDueContract_isSkipped() {
        AutoRenewal contract = givenDueContract(memberId);
        jdbcTemplate.update("UPDATE auto_renewals SET current_period_end = now() + interval '1 day' WHERE id = ?",
                contract.getId());

        assertThat(renewalService.process(contract.getId())).isEqualTo(Outcome.SKIPPED);
        assertThat(renewalPayments(contract)).isEmpty();
    }

    @Test
    void concurrentRuns_chargeOnce() throws Exception {
        AutoRenewal contract = givenDueContract(memberId);

        CompletableFuture<Outcome> first = CompletableFuture.supplyAsync(() -> renewalService.process(contract.getId()));
        CompletableFuture<Outcome> second = CompletableFuture.supplyAsync(() -> renewalService.process(contract.getId()));

        // 회원 잠금 때문에 하나만 결제·반영하고, 다른 하나는 앞선 결과를 보고 건너뛴다
        assertThat(List.of(first.get(10, TimeUnit.SECONDS), second.get(10, TimeUnit.SECONDS)))
                .containsExactlyInAnyOrder(Outcome.RENEWED, Outcome.SKIPPED);
        assertRenewed(contract);
    }

    // ===== 결제 없는 종료 =====

    @Test
    void cancelScheduledContract_expiresWithoutPayment() {
        AutoRenewal contract = givenDueContract(memberId);
        cancelService.cancel(memberId);

        assertThat(renewalService.process(contract.getId())).isEqualTo(Outcome.EXPIRED);

        assertEndedWithoutPayment(contract, "EXPIRED");
        assertThat(renewalPayments(contract)).isEmpty();
    }

    @Test
    void suspendedMember_expiresWithoutPayment() {
        AutoRenewal contract = givenDueContract(memberId);
        jdbcTemplate.update("UPDATE members SET status = 'SUSPENDED' WHERE id = ?", memberId);

        assertThat(renewalService.process(contract.getId())).isEqualTo(Outcome.EXPIRED);

        assertEndedWithoutPayment(contract, "EXPIRED");
        assertThat(renewalPayments(contract)).isEmpty();
    }

    @Test
    void planNoLongerOnSale_expiresWithoutPayment() {
        AutoRenewal contract = givenDueContract(memberId);
        jdbcTemplate.update("UPDATE plans SET active = false WHERE code = 'PRO'");   // cleanUp에서 되돌린다

        assertThat(renewalService.process(contract.getId())).isEqualTo(Outcome.EXPIRED);

        assertEndedWithoutPayment(contract, "EXPIRED");
        assertThat(renewalPayments(contract)).isEmpty();
    }

    // ===== 거절 =====

    @Test
    void declined_endsContractAsPaymentFailed_andKeepsCard() {
        AutoRenewal contract = givenDueContract(memberId);
        fakeGateway.nextCall(NextCall.DECLINE);

        assertThat(renewalService.process(contract.getId())).isEqualTo(Outcome.PAYMENT_FAILED);

        Payment payment = onlyRenewalPayment(contract);
        assertThat(payment.getStatus().name()).isEqualTo("FAILED");
        assertThat(payment.getFailureCode()).isEqualTo("REJECT_CARD_PAYMENT");
        assertEndedWithoutPayment(contract, "PAYMENT_FAILED");
        // 재시도 없음, 카드는 남긴다 (다시 구독할 때 쓸 수 있다)
        assertThat(renewalService.process(contract.getId())).isEqualTo(Outcome.SKIPPED);
        assertThat(billingKeyRepository.findById(contract.getBillingKeyId())).isPresent();
        assertThat(paidPeriodCount(memberId)).isEqualTo(1);
    }

    // ===== 통신 실패 → 다음 실행에서 확인 =====

    @Test
    void unavailable_keepsReady_thenNextRunChargesAgainWithSameOrder() {
        AutoRenewal contract = givenDueContract(memberId);
        fakeGateway.nextCall(NextCall.UNAVAILABLE);   // 토스까지 가지 못함 → 결제 기록 없음

        assertThat(renewalService.process(contract.getId())).isEqualTo(Outcome.PENDING);
        Payment ready = onlyRenewalPayment(contract);
        assertThat(ready.getStatus().name()).isEqualTo("READY");
        assertThat(reload(contract).getCurrentPeriodNo()).isEqualTo(1);

        // 다음 실행: 조회해도 기록이 없으므로 같은 주문번호로 다시 결제
        assertThat(renewalService.process(contract.getId())).isEqualTo(Outcome.RENEWED);
        assertRenewed(contract);
        assertThat(onlyRenewalPayment(contract).getOrderId()).isEqualTo(ready.getOrderId());
    }

    @Test
    void approvedButNoResponse_nextRunFindsApproval() {
        AutoRenewal contract = givenDueContract(memberId);
        fakeGateway.nextCall(NextCall.APPROVE_BUT_UNAVAILABLE);   // 결제는 됐는데 응답을 못 받음

        assertThat(renewalService.process(contract.getId())).isEqualTo(Outcome.PENDING);

        // 다음 실행: 조회로 승인을 확인해 반영한다 (다시 결제하지 않는다)
        assertThat(renewalService.process(contract.getId())).isEqualTo(Outcome.RENEWED);
        assertRenewed(contract);
    }

    @Test
    void lookupUnavailable_keepsReadyAgain() {
        AutoRenewal contract = givenDueContract(memberId);
        fakeGateway.nextCall(NextCall.UNAVAILABLE);
        renewalService.process(contract.getId());

        fakeGateway.nextCall(NextCall.UNAVAILABLE);   // 다음 실행의 조회도 실패

        assertThat(renewalService.process(contract.getId())).isEqualTo(Outcome.PENDING);
        assertThat(onlyRenewalPayment(contract).getStatus().name()).isEqualTo("READY");
        assertThat(reload(contract).getCurrentPeriodNo()).isEqualTo(1);
    }

    @Test
    void readyWithoutRecord_canceledMeanwhile_endsWithoutCharging() {
        AutoRenewal contract = givenDueContract(memberId);
        fakeGateway.nextCall(NextCall.UNAVAILABLE);
        renewalService.process(contract.getId());
        cancelService.cancel(memberId);   // 결과를 모르는 사이 해지

        assertThat(renewalService.process(contract.getId())).isEqualTo(Outcome.EXPIRED);

        Payment payment = onlyRenewalPayment(contract);
        assertThat(payment.getStatus().name()).isEqualTo("FAILED");
        assertThat(payment.getFailureCode()).isEqualTo("RENEWAL_NOT_CHARGED");
        assertThat(fakeGateway.findPaymentByOrderId(payment.getOrderId())).isEmpty();   // 결제하지 않았다
        assertEndedWithoutPayment(contract, "EXPIRED");
    }

    // ===== 해지·탈퇴와 겹칠 때 =====

    @Test
    void canceledWhilePaymentInFlight_extendsAndKeepsCancel() {
        AutoRenewal contract = givenDueContract(memberId);
        fakeGateway.nextCall(NextCall.APPROVE_BUT_UNAVAILABLE);
        renewalService.process(contract.getId());   // 토스에서는 승인됐지만 우리는 아직 모름
        cancelService.cancel(memberId);

        assertThat(renewalService.process(contract.getId())).isEqualTo(Outcome.RENEWED);

        // 결제는 반영하고(이미 돈이 나갔으므로 그 기간은 쓴다), 해지 예약은 유지한다
        assertRenewed(contract);
        assertThat(reload(contract).getStatus().name()).isEqualTo("CANCEL_SCHEDULED");
    }

    @Test
    void withdrawWhileRenewalReady_returns409_thenAllowedAfterResult() {
        AutoRenewal contract = givenDueContract(memberId);
        fakeGateway.nextCall(NextCall.APPROVE_BUT_UNAVAILABLE);
        renewalService.process(contract.getId());

        assertThatThrownBy(() -> memberService.withdraw(memberId,
                new WithdrawMemberRequest(PASSWORD, true, "그만 쓸래요")))
                .satisfies(e -> assertErrorCode(e, ErrorCode.RENEWAL_PAYMENT_IN_PROGRESS));
        assertThat(memberRepository.findById(memberId).orElseThrow().isWithdrawn()).isFalse();
        assertThat(reload(contract).getStatus().name()).isEqualTo("ACTIVE");

        // 결과가 확인되면 탈퇴할 수 있다 (갱신된 유료 기간이 있으므로 구독 확인 필요)
        assertThat(renewalService.process(contract.getId())).isEqualTo(Outcome.RENEWED);
        memberService.withdraw(memberId, new WithdrawMemberRequest(PASSWORD, true, "그만 쓸래요"));
        assertThat(memberRepository.findById(memberId).orElseThrow().isWithdrawn()).isTrue();
        assertThat(reload(contract).getEndType().name()).isEqualTo("WITHDRAWN");
    }

    // ===== 실행 전체 =====

    @Test
    void oneContractFails_otherContractsStillProcessed() {
        // 구매자 키 없는 계약(데이터 오류)은 예외 → 로그만 남기고 다음 계약을 처리한다
        Long brokenMemberId = givenMember();
        BillingKey brokenCard = billingKeyRepository.saveAndFlush(new BillingKey(brokenMemberId,
                "fake_bk_" + UUID.randomUUID(), FakePaymentGateway.CARD_COMPANY, FakePaymentGateway.CARD_MASKED_NUMBER));
        AutoRenewal broken = givenDueContract(brokenMemberId, brokenCard);
        AutoRenewal normal = givenDueContract(memberId);

        Map<Outcome, Integer> counts = renewalService.renewDueContracts();

        assertThat(counts.getOrDefault(Outcome.RENEWED, 0)).isGreaterThanOrEqualTo(1);
        assertRenewed(normal);
        AutoRenewal brokenAfter = reload(broken);
        assertThat(brokenAfter.getStatus().name()).isEqualTo("ACTIVE");
        assertThat(brokenAfter.getCurrentPeriodNo()).isEqualTo(1);
        assertThat(renewalPayments(broken)).isEmpty();
    }
}
