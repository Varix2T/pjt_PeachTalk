package com.peachfive.peachtalk.subscription;

import static org.assertj.core.api.Assertions.assertThat;

import com.peachfive.peachtalk.common.exception.BusinessException;
import com.peachfive.peachtalk.common.exception.ErrorCode;
import com.peachfive.peachtalk.subscription.dto.MySubscriptionResponse;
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
import com.peachfive.peachtalk.subscription.service.SubscriptionCancelService;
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
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;

// 해지 버튼 연타: 회원 행 잠금으로 하나씩 처리 → 200 하나, 409 ALREADY_CANCELED 하나
// 잠금이 없으면 두 요청이 같은 계약을 고쳐 늦게 저장하는 쪽이 버전 충돌로 500이 된다
// 두 트랜잭션이 각자 커밋해야 해서 @Transactional(롤백)을 쓰지 않고 끝나면 직접 지운다
@SpringBootTest
class SubscriptionCancelConcurrencyTest {

    @Autowired private SubscriptionCancelService subscriptionCancelService;
    @Autowired private MemberRepository memberRepository;
    @Autowired private PaymentCustomerRepository paymentCustomerRepository;
    @Autowired private SubscriptionRepository subscriptionRepository;
    @Autowired private PaymentRepository paymentRepository;
    @Autowired private BillingKeyRepository billingKeyRepository;
    @Autowired private AutoRenewalRepository autoRenewalRepository;
    @Autowired private JdbcTemplate jdbcTemplate;

    private Long memberId;

    @BeforeEach
    void setUp() {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        memberId = memberRepository.saveAndFlush(new Member("cancelrace-" + suffix + "@example.com", "hashed",
                "v" + suffix, LocalDate.of(2001, 3, 14), null)).getId();
        subscriptionRepository.saveAndFlush(Subscription.free(memberId));
        paymentCustomerRepository.saveAndFlush(PaymentCustomer.issue(memberId));

        OffsetDateTime start = OffsetDateTime.now().minusDays(3);
        OffsetDateTime end = start.plusMonths(1);
        Payment payment = paymentRepository.saveAndFlush(new Payment(memberId,
                "ord_" + UUID.randomUUID().toString().replace("-", ""), "FAKE", "PRO", 4900));
        subscriptionRepository.saveAndFlush(Subscription.paid(memberId, "PRO", payment.getId(), start, end));
        BillingKey card = billingKeyRepository.saveAndFlush(new BillingKey(memberId,
                "test-billing-key-" + UUID.randomUUID(), "신한", "53651011****333*"));
        autoRenewalRepository.saveAndFlush(AutoRenewal.start(memberId, "PRO", card.getId(), start, end));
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
    }

    @RepeatedTest(3)
    void cancelTwiceAtOnce_oneSucceeds_otherGetsAlreadyCanceled() throws Exception {
        CountDownLatch go = new CountDownLatch(1);
        List<CompletableFuture<Object>> calls = List.of(cancelAfter(go), cancelAfter(go));
        go.countDown();
        CompletableFuture.allOf(calls.toArray(CompletableFuture[]::new)).get(30, TimeUnit.SECONDS);

        List<Object> results = calls.stream().map(CompletableFuture::join).toList();
        assertThat(results).filteredOn(MySubscriptionResponse.class::isInstance).hasSize(1);
        assertThat(results).filteredOn(r -> r instanceof BusinessException e
                && e.getErrorCode() == ErrorCode.ALREADY_CANCELED).hasSize(1);

        String status = jdbcTemplate.queryForObject("SELECT status FROM auto_renewals WHERE member_id = ?",
                String.class, memberId);
        assertThat(status).isEqualTo("CANCEL_SCHEDULED");
    }

    // go가 열리면 해지하고, 결과(응답 또는 예외)를 돌려준다
    private CompletableFuture<Object> cancelAfter(CountDownLatch go) {
        return CompletableFuture.supplyAsync(() -> {
            try {
                go.await(5, TimeUnit.SECONDS);
                return subscriptionCancelService.cancel(memberId);
            } catch (Exception e) {
                return e;
            }
        });
    }
}
