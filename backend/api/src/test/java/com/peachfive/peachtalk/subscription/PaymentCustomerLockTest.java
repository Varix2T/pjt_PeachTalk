package com.peachfive.peachtalk.subscription;

import static org.assertj.core.api.Assertions.assertThat;

import com.peachfive.peachtalk.subscription.entity.PaymentCustomer;
import com.peachfive.peachtalk.subscription.repository.PaymentCustomerRepository;
import com.peachfive.peachtalk.user.entity.Member;
import com.peachfive.peachtalk.user.repository.MemberRepository;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;

// 구매자 키 행 잠금(SELECT ... FOR UPDATE)이 실제로 두 번째 요청을 기다리게 하는지 확인한다
// 두 트랜잭션이 각자 커밋해야 해서 @Transactional(롤백)을 쓰지 않는다 → 끝나면 직접 지운다
@SpringBootTest
class PaymentCustomerLockTest {

    @Autowired private PaymentCustomerRepository paymentCustomerRepository;
    @Autowired private MemberRepository memberRepository;
    @Autowired private TransactionTemplate transactionTemplate;
    @Autowired private JdbcTemplate jdbcTemplate;

    private Long memberId;

    @BeforeEach
    void createCustomer() {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        memberId = memberRepository.saveAndFlush(new Member("lock-" + suffix + "@example.com", "hashed",
                "l" + suffix, LocalDate.of(2001, 3, 14), null)).getId();
        paymentCustomerRepository.saveAndFlush(PaymentCustomer.issue(memberId));
    }

    @AfterEach
    void cleanUp() {
        jdbcTemplate.update("DELETE FROM payment_customers WHERE member_id = ?", memberId);
        jdbcTemplate.update("DELETE FROM members WHERE id = ?", memberId);
    }

    @Test
    void secondLock_waitsUntilFirstTransactionEnds() throws Exception {
        List<String> events = new CopyOnWriteArrayList<>();
        CountDownLatch firstLocked = new CountDownLatch(1);

        CompletableFuture<Void> first = CompletableFuture.runAsync(() -> transactionTemplate.executeWithoutResult(tx -> {
            paymentCustomerRepository.findByIdForUpdate(memberId).orElseThrow();
            events.add("first-locked");
            firstLocked.countDown();
            pause(500);   // 토스 결제를 기다리는 동안이라고 보면 된다
            events.add("first-done");
        }));

        firstLocked.await(5, TimeUnit.SECONDS);
        CompletableFuture<Void> second = CompletableFuture.runAsync(() -> transactionTemplate.executeWithoutResult(tx -> {
            paymentCustomerRepository.findByIdForUpdate(memberId).orElseThrow();
            events.add("second-locked");
        }));

        CompletableFuture.allOf(first, second).get(10, TimeUnit.SECONDS);

        assertThat(events).containsExactly("first-locked", "first-done", "second-locked");
    }

    private static void pause(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }
}
