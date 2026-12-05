package com.peachfive.peachtalk.subscription;

import static org.assertj.core.api.Assertions.assertThat;

import com.peachfive.peachtalk.common.exception.BusinessException;
import com.peachfive.peachtalk.common.exception.ErrorCode;
import com.peachfive.peachtalk.subscription.dto.CreateOrderResponse;
import com.peachfive.peachtalk.subscription.dto.IssuedCard;
import com.peachfive.peachtalk.subscription.dto.MySubscriptionResponse;
import com.peachfive.peachtalk.subscription.dto.StartSubscriptionRequest;
import com.peachfive.peachtalk.subscription.entity.BillingKey;
import com.peachfive.peachtalk.subscription.entity.Subscription;
import com.peachfive.peachtalk.subscription.repository.BillingKeyRepository;
import com.peachfive.peachtalk.subscription.repository.SubscriptionRepository;
import com.peachfive.peachtalk.subscription.service.CardService;
import com.peachfive.peachtalk.subscription.service.FakePaymentGateway;
import com.peachfive.peachtalk.subscription.service.PaymentOrderService;
import com.peachfive.peachtalk.subscription.service.SubscriptionStartService;
import com.peachfive.peachtalk.user.entity.Member;
import com.peachfive.peachtalk.user.repository.MemberRepository;
import java.time.LocalDate;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.RepeatedTest;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;

// 같은 카드로 구독 시작과 카드 삭제가 동시에 오는 경우
// 둘 다 회원 행을 잠그므로 하나씩 처리된다 → (구독 200 + 삭제 409) 또는 (삭제 204 + 구독 404) 중 하나
// 지워진 카드로 계약이 생기는 일은 없어야 한다
// 두 트랜잭션이 각자 커밋해야 해서 @Transactional(롤백)을 쓰지 않고 끝나면 직접 지운다
@SpringBootTest
class CardDeleteConcurrencyTest {

    private static final String DELETED = "deleted";

    @Autowired private CardService cardService;
    @Autowired private SubscriptionStartService subscriptionStartService;
    @Autowired private PaymentOrderService paymentOrderService;
    @Autowired private FakePaymentGateway fakeGateway;
    @Autowired private MemberRepository memberRepository;
    @Autowired private SubscriptionRepository subscriptionRepository;
    @Autowired private BillingKeyRepository billingKeyRepository;
    @Autowired private JdbcTemplate jdbcTemplate;

    private Long memberId;

    @BeforeEach
    void setUp() {
        fakeGateway.reset();
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        memberId = memberRepository.saveAndFlush(new Member("cardrace-" + suffix + "@example.com", "hashed",
                "r" + suffix, LocalDate.of(2001, 3, 14), null)).getId();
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

    // 순서가 매번 달라질 수 있어 여러 번 돌린다
    @RepeatedTest(5)
    void startAndDeleteSameCard_onlyOneWins() throws Exception {
        CreateOrderResponse order = paymentOrderService.createOrder(memberId, "PRO");
        IssuedCard issued = fakeGateway.issueBillingKey(order.customerKey(), "auth-" + UUID.randomUUID());
        BillingKey card = billingKeyRepository.saveAndFlush(new BillingKey(memberId, issued.billingKey(),
                issued.cardCompany(), issued.cardMaskedNumber()));

        CountDownLatch go = new CountDownLatch(1);
        CompletableFuture<Object> start = runAfter(go, () -> subscriptionStartService.start(memberId,
                new StartSubscriptionRequest(order.orderId(), null, null, card.getId())));
        CompletableFuture<Object> delete = runAfter(go, () -> {
            cardService.deleteMyCard(memberId, card.getId());
            return DELETED;
        });
        go.countDown();
        CompletableFuture.allOf(start, delete).get(30, TimeUnit.SECONDS);

        Object startResult = start.join();
        Object deleteResult = delete.join();
        boolean subscribedFirst = startResult instanceof MySubscriptionResponse;

        if (subscribedFirst) {
            assertThat(errorCode(deleteResult)).isEqualTo(ErrorCode.CARD_IN_USE);
            assertThat(billingKeyRepository.findById(card.getId())).isPresent();
        } else {
            assertThat(deleteResult).isEqualTo(DELETED);
            assertThat(errorCode(startResult)).isEqualTo(ErrorCode.CARD_NOT_FOUND);
            assertThat(count("auto_renewals")).isZero();
        }
        // 어느 쪽이든 계약은 남아 있는 카드만 가리킨다
        Integer orphan = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM auto_renewals a WHERE a.member_id = ? "
                + "AND NOT EXISTS (SELECT 1 FROM billing_keys b WHERE b.id = a.billing_key_id)", Integer.class, memberId);
        assertThat(orphan).isZero();
    }

    private int count(String table) {
        Integer n = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM " + table + " WHERE member_id = ?",
                Integer.class, memberId);
        return n == null ? 0 : n;
    }

    private static ErrorCode errorCode(Object result) {
        return result instanceof BusinessException e ? e.getErrorCode() : null;
    }

    // go가 열리면 실행하고, 결과(응답 또는 예외)를 돌려준다
    private static CompletableFuture<Object> runAfter(CountDownLatch go, Supplier<Object> call) {
        return CompletableFuture.supplyAsync(() -> {
            try {
                go.await(5, TimeUnit.SECONDS);
                return call.get();
            } catch (Exception e) {
                return e;
            }
        });
    }
}
