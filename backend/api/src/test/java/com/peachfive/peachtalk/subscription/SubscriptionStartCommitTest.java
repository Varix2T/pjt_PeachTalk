package com.peachfive.peachtalk.subscription;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.peachfive.peachtalk.common.exception.BusinessException;
import com.peachfive.peachtalk.common.exception.ErrorCode;
import com.peachfive.peachtalk.subscription.dto.BillingPaymentRequest;
import com.peachfive.peachtalk.subscription.dto.CreateOrderResponse;
import com.peachfive.peachtalk.subscription.dto.MySubscriptionResponse;
import com.peachfive.peachtalk.subscription.dto.StartSubscriptionRequest;
import com.peachfive.peachtalk.subscription.entity.Subscription;
import com.peachfive.peachtalk.subscription.exception.PaymentDeclinedException;
import com.peachfive.peachtalk.subscription.repository.SubscriptionRepository;
import com.peachfive.peachtalk.subscription.service.FakePaymentGateway;
import com.peachfive.peachtalk.subscription.service.FakePaymentGateway.NextCall;
import com.peachfive.peachtalk.subscription.service.PaymentOrderService;
import com.peachfive.peachtalk.subscription.service.SubscriptionStartService;
import com.peachfive.peachtalk.user.entity.Member;
import com.peachfive.peachtalk.user.repository.MemberRepository;
import java.time.LocalDate;
import java.util.List;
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

// 구독 시작이 실제로 커밋되는 모습을 확인한다. 그래서 @Transactional(롤백)을 쓰지 않고 끝나면 직접 지운다
// - 거절(402)·통신 실패(502) 뒤에도 FAILED 기록·새 카드가 DB에 남는지 (noRollbackFor)
// - 그 밖의 오류(409 등)는 아무것도 남기지 않는지
// - 같은 회원의 동시 요청이 회원 행 잠금으로 한 번만 결제되는지
@SpringBootTest
class SubscriptionStartCommitTest {

    @Autowired private SubscriptionStartService subscriptionStartService;
    @Autowired private PaymentOrderService paymentOrderService;
    @Autowired private FakePaymentGateway fakeGateway;
    @Autowired private MemberRepository memberRepository;
    @Autowired private SubscriptionRepository subscriptionRepository;
    @Autowired private JdbcTemplate jdbcTemplate;

    private Long memberId;

    @BeforeEach
    void setUp() {
        fakeGateway.reset();
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        memberId = memberRepository.saveAndFlush(new Member("commit-" + suffix + "@example.com", "hashed",
                "c" + suffix, LocalDate.of(2001, 3, 14), null)).getId();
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

    private StartSubscriptionRequest newCard(CreateOrderResponse order) {
        return new StartSubscriptionRequest(order.orderId(), order.customerKey(), "test-auth-key", null);
    }

    private String paymentStatus(String orderId) {
        return jdbcTemplate.queryForObject("SELECT status FROM payments WHERE order_id = ?", String.class, orderId);
    }

    private int count(String table) {
        Integer n = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM " + table + " WHERE member_id = ?",
                Integer.class, memberId);
        return n == null ? 0 : n;
    }

    // ── 실패해도 남아야 하는 것 ─────────────────────

    @Test
    void declinedFirstPayment_commitsFailedRecord_andNewCard() {
        CreateOrderResponse order = paymentOrderService.createOrder(memberId, "PRO");
        // 이 주문번호의 거절 결과를 가짜 연결부에 먼저 남겨 둔다 → 카드 등록은 되고 결제만 거절
        fakeGateway.nextCall(NextCall.DECLINE);
        assertThatThrownBy(() -> fakeGateway.payWithBillingKey(new BillingPaymentRequest("none",
                order.customerKey(), order.orderId(), "피치톡 Pro 1개월", 4900)))
                .isInstanceOf(PaymentDeclinedException.class);

        assertThatThrownBy(() -> subscriptionStartService.start(memberId, newCard(order)))
                .isInstanceOf(PaymentDeclinedException.class);

        assertThat(paymentStatus(order.orderId())).isEqualTo("FAILED");
        assertThat(count("billing_keys")).isEqualTo(1);
        assertThat(count("auto_renewals")).isZero();
    }

    @Test
    void gatewayUnavailable_commitsNothingButKeepsOrderReady() {
        CreateOrderResponse order = paymentOrderService.createOrder(memberId, "PRO");
        fakeGateway.nextCall(NextCall.UNAVAILABLE);   // 카드 등록 단계에서 통신 실패

        assertThatThrownBy(() -> subscriptionStartService.start(memberId, newCard(order)))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(ErrorCode.PG_UNAVAILABLE);

        assertThat(paymentStatus(order.orderId())).isEqualTo("READY");
        assertThat(count("auto_renewals")).isZero();
    }

    @Test
    void otherErrors_rollBack_andLeaveNoCard() {
        CreateOrderResponse order = paymentOrderService.createOrder(memberId, "PRO");

        assertThatThrownBy(() -> subscriptionStartService.start(memberId,
                new StartSubscriptionRequest(order.orderId(), "cus-someone-else", "test-auth-key", null)))
                .isInstanceOf(BusinessException.class);

        assertThat(paymentStatus(order.orderId())).isEqualTo("READY");
        assertThat(count("billing_keys")).isZero();
    }

    // ── 동시 요청 ───────────────────────────────

    @Test
    void sameOrderTwiceAtOnce_paysOnce_andBothGetSameResult() throws Exception {
        CreateOrderResponse order = paymentOrderService.createOrder(memberId, "PRO");

        List<Object> results = runTogether(
                () -> subscriptionStartService.start(memberId, newCard(order)),
                () -> subscriptionStartService.start(memberId, newCard(order)));

        assertThat(results).allMatch(MySubscriptionResponse.class::isInstance);
        assertThat(results.get(0)).isEqualTo(results.get(1));
        assertThat(count("auto_renewals")).isEqualTo(1);
        assertThat(count("billing_keys")).isEqualTo(1);   // 두 번째 요청은 카드도 새로 등록하지 않는다
        assertThat(paymentStatus(order.orderId())).isEqualTo("APPROVED");
    }

    @Test
    void twoOrdersAtOnce_onlyOneIsCharged_otherGets409() throws Exception {
        CreateOrderResponse first = paymentOrderService.createOrder(memberId, "PRO");
        CreateOrderResponse second = paymentOrderService.createOrder(memberId, "MAX");

        List<Object> results = runTogether(
                () -> subscriptionStartService.start(memberId, newCard(first)),
                () -> subscriptionStartService.start(memberId, newCard(second)));

        assertThat(results).filteredOn(MySubscriptionResponse.class::isInstance).hasSize(1);
        assertThat(results).filteredOn(r -> r instanceof BusinessException e
                && e.getErrorCode() == ErrorCode.ALREADY_SUBSCRIBED).hasSize(1);
        assertThat(count("auto_renewals")).isEqualTo(1);

        // 진 쪽 주문은 토스(가짜)에 결제 요청 자체가 가지 않았다
        String loser = "APPROVED".equals(paymentStatus(first.orderId())) ? second.orderId() : first.orderId();
        assertThat(paymentStatus(loser)).isEqualTo("READY");
        assertThat(fakeGateway.findPaymentByOrderId(loser)).isEmpty();
    }

    // 두 작업을 거의 동시에 시작하고, 각 결과(응답 또는 예외)를 순서대로 돌려준다
    @SafeVarargs
    private List<Object> runTogether(java.util.function.Supplier<Object>... calls) throws Exception {
        CountDownLatch go = new CountDownLatch(1);
        List<CompletableFuture<Object>> futures = java.util.Arrays.stream(calls)
                .map(call -> CompletableFuture.supplyAsync(() -> {
                    try {
                        go.await(5, TimeUnit.SECONDS);
                        return call.get();
                    } catch (Exception e) {
                        return e;
                    }
                }))
                .toList();
        go.countDown();
        CompletableFuture.allOf(futures.toArray(CompletableFuture[]::new)).get(30, TimeUnit.SECONDS);
        return futures.stream().map(CompletableFuture::join).toList();
    }
}
