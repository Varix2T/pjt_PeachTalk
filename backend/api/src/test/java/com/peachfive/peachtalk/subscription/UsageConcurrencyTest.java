package com.peachfive.peachtalk.subscription;

import static org.assertj.core.api.Assertions.assertThat;

import com.peachfive.peachtalk.common.config.ClockConfig;
import com.peachfive.peachtalk.common.exception.BusinessException;
import com.peachfive.peachtalk.common.exception.ErrorCode;
import com.peachfive.peachtalk.subscription.entity.UsageType;
import com.peachfive.peachtalk.subscription.service.UsageService;
import com.peachfive.peachtalk.user.entity.Member;
import com.peachfive.peachtalk.user.repository.MemberRepository;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;

// 하루 사용량 동시 요청·롤백 (S15P31C109-222)
// - 다른 캐릭터에게 동시에 보내도(요청 키가 다름) 한도까지만 성공한다 (daily_usages 조건부 UPSERT)
// - 같은 메시지 재시도가 동시에 와도 한 번만 센다 (usage_charges 고유 키 + 행 잠금)
// - 한도 초과(429)면 차감 기록도 롤백되어 남지 않는다
// 차감이 각자 커밋되어야 해서 @Transactional(롤백)을 쓰지 않고 끝나면 직접 지운다
@SpringBootTest
class UsageConcurrencyTest {

    private static final int FREE_LIMIT = 20;
    private static final int THREADS = 10;

    @Autowired private UsageService usageService;
    @Autowired private MemberRepository memberRepository;
    @Autowired private JdbcTemplate jdbcTemplate;

    private Long memberId;

    @BeforeEach
    void setUp() {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        memberId = memberRepository.saveAndFlush(new Member("usagerace-" + suffix + "@example.com", "hashed",
                "q" + suffix, LocalDate.of(2001, 3, 14), null)).getId();
    }

    // 외래 키 순서대로 지운다 (차감 기록·사용량 → 회원)
    @AfterEach
    void cleanUp() {
        jdbcTemplate.update("DELETE FROM usage_charges WHERE member_id = ?", memberId);
        jdbcTemplate.update("DELETE FROM daily_usages WHERE member_id = ?", memberId);
        jdbcTemplate.update("DELETE FROM members WHERE id = ?", memberId);
    }

    private void setUsedToday(int used) {
        jdbcTemplate.update("INSERT INTO daily_usages (member_id, usage_date, usage_type, used_count) "
                + "VALUES (?, ?, 'CHAT', ?)", memberId, LocalDate.now(ClockConfig.KST), used);
    }

    private int usedToday() {
        Integer used = jdbcTemplate.queryForObject("SELECT COALESCE(SUM(used_count), 0) FROM daily_usages "
                + "WHERE member_id = ? AND usage_type = 'CHAT'", Integer.class, memberId);
        return used == null ? 0 : used;
    }

    private int chargeRecords() {
        Integer n = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM usage_charges WHERE member_id = ?",
                Integer.class, memberId);
        return n == null ? 0 : n;
    }

    // 키마다 동시에 charge를 부르고, 결과(남은 횟수 또는 오류 코드)를 모은다
    private List<Object> chargeAtOnce(List<String> keys) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(keys.size());
        try {
            CountDownLatch go = new CountDownLatch(1);
            List<CompletableFuture<Object>> calls = keys.stream()
                    .map(key -> CompletableFuture.supplyAsync(() -> {
                        try {
                            go.await(5, TimeUnit.SECONDS);
                            return (Object) usageService.charge(memberId, UsageType.CHAT, key);
                        } catch (BusinessException e) {
                            return e.getErrorCode();
                        } catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                            return e;
                        }
                    }, pool))
                    .toList();
            go.countDown();
            CompletableFuture.allOf(calls.toArray(CompletableFuture[]::new)).get(30, TimeUnit.SECONDS);
            return calls.stream().map(CompletableFuture::join).toList();
        } finally {
            pool.shutdownNow();
        }
    }

    // 2회 남았을 때 서로 다른 요청 10개가 동시에 와도 2개만 성공하고 나머지는 429
    // 실패한 8개의 차감 기록은 롤백되어 남지 않는다
    @RepeatedTest(3)
    void differentRequestsAtOnce_onlyUpToLimitSucceed() throws Exception {
        setUsedToday(FREE_LIMIT - 2);
        List<String> keys = IntStream.range(0, THREADS).mapToObj(i -> "race-" + i).toList();

        List<Object> results = chargeAtOnce(keys);

        assertThat(results.stream().filter(Integer.class::isInstance)).hasSize(2);
        assertThat(results.stream().filter(ErrorCode.USAGE_LIMIT_EXCEEDED::equals)).hasSize(THREADS - 2);
        assertThat(usedToday()).isEqualTo(FREE_LIMIT);
        assertThat(chargeRecords()).isEqualTo(2);
    }

    // 같은 요청 키가 동시에 와도 한 번만 센다
    @RepeatedTest(3)
    void sameRequestAtOnce_countsOnce() throws Exception {
        List<String> keys = IntStream.range(0, THREADS).mapToObj(i -> "same-key").toList();

        List<Object> results = chargeAtOnce(keys);

        assertThat(results).allMatch(r -> Integer.valueOf(FREE_LIMIT - 1).equals(r));
        assertThat(usedToday()).isEqualTo(1);
        assertThat(chargeRecords()).isEqualTo(1);
    }

    // 한도 초과(429)면 사용량도 차감 기록도 남지 않는다 → 나중에 환불이 와도 뺄 것이 없다
    @Test
    void limitExceeded_leavesNoChargeRecord() {
        setUsedToday(FREE_LIMIT);

        ErrorCode code = null;
        try {
            usageService.charge(memberId, UsageType.CHAT, "over");
        } catch (BusinessException e) {
            code = e.getErrorCode();
        }
        usageService.refund(memberId, UsageType.CHAT, "over");

        assertThat(code).isEqualTo(ErrorCode.USAGE_LIMIT_EXCEEDED);
        assertThat(chargeRecords()).isZero();
        assertThat(usedToday()).isEqualTo(FREE_LIMIT);
    }
}
