package com.peachfive.peachtalk.subscription;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.peachfive.peachtalk.common.config.ClockConfig;
import com.peachfive.peachtalk.common.exception.BusinessException;
import com.peachfive.peachtalk.common.exception.ErrorCode;
import com.peachfive.peachtalk.subscription.entity.AutoRenewal;
import com.peachfive.peachtalk.subscription.entity.BillingKey;
import com.peachfive.peachtalk.subscription.entity.Payment;
import com.peachfive.peachtalk.subscription.entity.Subscription;
import com.peachfive.peachtalk.subscription.entity.UsageType;
import com.peachfive.peachtalk.subscription.repository.AutoRenewalRepository;
import com.peachfive.peachtalk.subscription.repository.BillingKeyRepository;
import com.peachfive.peachtalk.subscription.repository.DailyUsageRepository;
import com.peachfive.peachtalk.subscription.repository.PaymentRepository;
import com.peachfive.peachtalk.subscription.repository.PlanLimitRepository;
import com.peachfive.peachtalk.subscription.repository.SubscriptionRepository;
import com.peachfive.peachtalk.subscription.repository.UsageChargeRepository;
import com.peachfive.peachtalk.subscription.service.SubscriptionService;
import com.peachfive.peachtalk.subscription.service.UsageService;
import com.peachfive.peachtalk.user.entity.Member;
import com.peachfive.peachtalk.user.repository.MemberRepository;
import jakarta.persistence.EntityManager;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

// 하루 사용량 차감·환불 (S15P31C109-222)
// 플랜 한도(FREE 20·PRO 100), 같은 요청 중복 차감·중복 환불 방지, 자정 전후 날짜, 플랜 변경을 확인한다
// @Transactional: 테스트마다 끝나면 롤백된다
//  - 그래서 차감이 이 테스트 트랜잭션에 합쳐진다. "429면 차감 기록도 롤백"과 동시 요청은 UsageConcurrencyTest에서 따로 확인한다
// 날짜가 걸린 테스트는 시각을 고정한 Clock으로 UsageService를 직접 만든다
@SpringBootTest
@Transactional
class UsageServiceTest {

    private static final int FREE_LIMIT = 20;
    private static final int PRO_LIMIT = 100;

    @Autowired private UsageService usageService;
    @Autowired private DailyUsageRepository dailyUsageRepository;
    @Autowired private UsageChargeRepository usageChargeRepository;
    @Autowired private PlanLimitRepository planLimitRepository;
    @Autowired private SubscriptionService subscriptionService;
    @Autowired private MemberRepository memberRepository;
    @Autowired private PaymentRepository paymentRepository;
    @Autowired private SubscriptionRepository subscriptionRepository;
    @Autowired private BillingKeyRepository billingKeyRepository;
    @Autowired private AutoRenewalRepository autoRenewalRepository;
    @Autowired private JdbcTemplate jdbcTemplate;
    @Autowired private EntityManager entityManager;

    private Long memberId;

    @BeforeEach
    void setUp() {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        memberId = memberRepository.saveAndFlush(new Member("usage-" + suffix + "@example.com", "hashed",
                "u" + suffix, LocalDate.of(2001, 3, 14), null)).getId();
    }

    // ── 도우미 ─────────────────────────────

    private static LocalDate today() {
        return LocalDate.now(ClockConfig.KST);
    }

    // 고정한 시각(KST)으로 동작하는 UsageService. 플랜 판단(SubscriptionService)은 실제 시각을 쓴다
    private UsageService usageServiceAt(LocalDateTime kstTime) {
        Clock fixed = Clock.fixed(kstTime.atZone(ClockConfig.KST).toInstant(), ClockConfig.KST);
        return new UsageService(dailyUsageRepository, usageChargeRepository, planLimitRepository,
                subscriptionService, fixed);
    }

    // DB에 반영된 사용 횟수 (행이 없으면 null)
    private Integer usedOn(LocalDate date, UsageType type) {
        entityManager.flush();
        List<Integer> rows = jdbcTemplate.queryForList(
                "SELECT used_count FROM daily_usages WHERE member_id = ? AND usage_date = ? AND usage_type = ?",
                Integer.class, memberId, date, type.name());
        return rows.isEmpty() ? null : rows.getFirst();
    }

    // 차감 기록 상태와 날짜 (없으면 null)
    private String chargeRecord(String requestKey) {
        entityManager.flush();
        List<String> rows = jdbcTemplate.queryForList(
                "SELECT status || ' ' || usage_date FROM usage_charges WHERE member_id = ? AND request_key = ?",
                String.class, memberId, requestKey);
        return rows.isEmpty() ? null : rows.getFirst();
    }

    private void setUsed(LocalDate date, int used) {
        jdbcTemplate.update("""
                INSERT INTO daily_usages (member_id, usage_date, usage_type, used_count) VALUES (?, ?, 'CHAT', ?)
                ON CONFLICT (member_id, usage_date, usage_type) DO UPDATE SET used_count = EXCLUDED.used_count
                """, memberId, date, used);
    }

    private void subscribePaid(String planCode, OffsetDateTime start, OffsetDateTime end) {
        Payment payment = paymentRepository.saveAndFlush(
                new Payment(memberId, "order-" + UUID.randomUUID(), "TOSS", planCode, 4900));
        subscriptionRepository.saveAndFlush(Subscription.paid(memberId, planCode, payment.getId(), start, end));
    }

    // 살아 있는 자동 갱신 계약 (ACTIVE)
    private void activeContract(String planCode, OffsetDateTime start, OffsetDateTime periodEnd) {
        BillingKey card = billingKeyRepository.saveAndFlush(
                new BillingKey(memberId, "test-billing-key-" + UUID.randomUUID(), "신한", "53651011****333*"));
        autoRenewalRepository.saveAndFlush(AutoRenewal.start(memberId, planCode, card.getId(), start, periodEnd));
    }

    private static ErrorCode errorCodeOf(Runnable call) {
        try {
            call.run();
            return null;
        } catch (BusinessException e) {
            return e.getErrorCode();
        }
    }

    // ── 차감 ─────────────────────────────

    @Test
    void charge_returnsRemaining_untilLimit_thenThrows429() {
        for (int i = 1; i <= FREE_LIMIT; i++) {
            assertThat(usageService.charge(memberId, UsageType.CHAT, "k" + i)).isEqualTo(FREE_LIMIT - i);
        }

        assertThatThrownBy(() -> usageService.charge(memberId, UsageType.CHAT, "k-over"))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(ErrorCode.USAGE_LIMIT_EXCEEDED);
        assertThat(usedOn(today(), UsageType.CHAT)).isEqualTo(FREE_LIMIT);   // 한도를 넘지 않음
    }

    // FREE는 plan_limits에 TTS 행이 없다 → 기능 미제공(한도 0) → 첫 요청부터 429, 사용량 행도 생기지 않음
    @Test
    void charge_withoutLimitRow_throws429_andAddsNoUsage() {
        assertThat(errorCodeOf(() -> usageService.charge(memberId, UsageType.TTS, "tts-1")))
                .isEqualTo(ErrorCode.USAGE_LIMIT_EXCEEDED);
        assertThat(usedOn(today(), UsageType.TTS)).isNull();
    }

    @Test
    void charge_sameKeyTwice_countsOnce() {
        assertThat(usageService.charge(memberId, UsageType.CHAT, "same")).isEqualTo(19);
        assertThat(usageService.charge(memberId, UsageType.CHAT, "same")).isEqualTo(19);

        assertThat(usedOn(today(), UsageType.CHAT)).isEqualTo(1);
        assertThat(chargeRecord("same")).isEqualTo("CHARGED " + today());
    }

    // 같은 키라도 회원이 다르면 다른 요청이다 (고유 키에 member_id 포함)
    @Test
    void charge_sameKeyOtherMember_isSeparate() {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        Long other = memberRepository.saveAndFlush(new Member("usage2-" + suffix + "@example.com", "hashed",
                "v" + suffix, LocalDate.of(2001, 3, 14), null)).getId();

        usageService.charge(memberId, UsageType.CHAT, "shared");
        assertThat(usageService.charge(other, UsageType.CHAT, "shared")).isEqualTo(19);
    }

    // ── 환불 ─────────────────────────────

    @Test
    void refund_returnsOneUse_andMarksRefunded() {
        usageService.charge(memberId, UsageType.CHAT, "r1");

        usageService.refund(memberId, UsageType.CHAT, "r1");

        assertThat(usedOn(today(), UsageType.CHAT)).isZero();
        assertThat(chargeRecord("r1")).isEqualTo("REFUNDED " + today());
        assertThat(usageService.getRemaining(memberId, UsageType.CHAT)).isEqualTo(FREE_LIMIT);
    }

    @Test
    void refund_twice_refundsOnce() {
        usageService.charge(memberId, UsageType.CHAT, "a");
        usageService.charge(memberId, UsageType.CHAT, "b");

        usageService.refund(memberId, UsageType.CHAT, "a");
        usageService.refund(memberId, UsageType.CHAT, "a");

        assertThat(usedOn(today(), UsageType.CHAT)).isEqualTo(1);   // b는 그대로 남음
    }

    @Test
    void refund_withoutCharge_doesNothing() {
        usageService.charge(memberId, UsageType.CHAT, "a");

        usageService.refund(memberId, UsageType.CHAT, "never-charged");

        assertThat(usedOn(today(), UsageType.CHAT)).isEqualTo(1);
        assertThat(chargeRecord("never-charged")).isNull();
    }

    // 다른 이유로 사용량이 이미 0이어도 음수가 되지 않는다
    @Test
    void refund_neverGoesBelowZero() {
        usageService.charge(memberId, UsageType.CHAT, "a");
        setUsed(today(), 0);

        usageService.refund(memberId, UsageType.CHAT, "a");

        assertThat(usedOn(today(), UsageType.CHAT)).isZero();
    }

    // 답을 못 받아 환불된 메시지를 다시 보내면 다시 센다
    @Test
    void charge_afterRefund_countsAgain() {
        usageService.charge(memberId, UsageType.CHAT, "again");
        usageService.refund(memberId, UsageType.CHAT, "again");

        assertThat(usageService.charge(memberId, UsageType.CHAT, "again")).isEqualTo(19);

        assertThat(usedOn(today(), UsageType.CHAT)).isEqualTo(1);
        assertThat(chargeRecord("again")).isEqualTo("CHARGED " + today());
    }

    // ── 날짜 (KST 0시 기준) ─────────────────────────────

    // 23:59:50에 차감하고 0:00:20에 환불 → 차감한 날(11/5)에서 빠지고, 다음 날(11/6)은 건드리지 않는다
    @Test
    void refund_afterMidnight_returnsToChargedDate() {
        LocalDate day1 = LocalDate.of(2026, 11, 5);
        LocalDate day2 = day1.plusDays(1);
        usageServiceAt(day1.atTime(23, 59, 50)).charge(memberId, UsageType.CHAT, "midnight");
        UsageService nextDay = usageServiceAt(day2.atTime(0, 0, 20));
        nextDay.charge(memberId, UsageType.CHAT, "next-day");

        nextDay.refund(memberId, UsageType.CHAT, "midnight");

        assertThat(usedOn(day1, UsageType.CHAT)).isZero();
        assertThat(usedOn(day2, UsageType.CHAT)).isEqualTo(1);
    }

    // 날짜가 바뀌면 사용량은 0부터 다시 센다
    @Test
    void charge_onNextDay_startsFromZero() {
        LocalDate day1 = LocalDate.of(2026, 11, 5);
        setUsed(day1, FREE_LIMIT);

        int remaining = usageServiceAt(day1.plusDays(1).atTime(0, 0, 1)).charge(memberId, UsageType.CHAT, "new-day");

        assertThat(remaining).isEqualTo(FREE_LIMIT - 1);
    }

    // 어제 환불된 메시지를 오늘 다시 보내면 오늘 횟수로 센다
    @Test
    void charge_afterRefundOnPreviousDay_countsOnToday() {
        LocalDate day1 = LocalDate.of(2026, 11, 5);
        LocalDate day2 = day1.plusDays(1);
        UsageService first = usageServiceAt(day1.atTime(23, 59, 50));
        first.charge(memberId, UsageType.CHAT, "carry");
        first.refund(memberId, UsageType.CHAT, "carry");

        usageServiceAt(day2.atTime(9, 0)).charge(memberId, UsageType.CHAT, "carry");

        assertThat(usedOn(day1, UsageType.CHAT)).isZero();
        assertThat(usedOn(day2, UsageType.CHAT)).isEqualTo(1);
        assertThat(chargeRecord("carry")).isEqualTo("CHARGED " + day2);
    }

    // ── 플랜 ─────────────────────────────

    @Test
    void paidPlan_usesItsLimit() {
        OffsetDateTime now = OffsetDateTime.now(ClockConfig.KST);
        subscribePaid("PRO", now.minusDays(1), now.plusDays(29));

        assertThat(usageService.charge(memberId, UsageType.CHAT, "pro")).isEqualTo(PRO_LIMIT - 1);
    }

    // 유료 기간이 끝나면 바로 FREE 한도
    @Test
    void expiredPaidPlan_usesFreeLimit() {
        OffsetDateTime now = OffsetDateTime.now(ClockConfig.KST);
        subscribePaid("PRO", now.minusDays(31), now.minusMinutes(1));

        assertThat(usageService.charge(memberId, UsageType.CHAT, "expired")).isEqualTo(FREE_LIMIT - 1);
    }

    // 기간은 끝났지만 자동 갱신 계약이 갱신 대기 중이면 유예 기간 동안 유료 한도 유지 (S15P31C109-299)
    @Test
    void renewalPending_keepsPaidLimit() {
        OffsetDateTime now = OffsetDateTime.now(ClockConfig.KST);
        OffsetDateTime end = now.minusMinutes(1);
        subscribePaid("PRO", end.minusMonths(1), end);
        activeContract("PRO", end.minusMonths(1), end);

        assertThat(usageService.charge(memberId, UsageType.CHAT, "pending")).isEqualTo(PRO_LIMIT - 1);
        assertThat(usageService.getTodayUsage(memberId).planCode()).isEqualTo("PRO");
    }

    // 갱신 대기여도 유예 기간(24시간)이 지나면 FREE 한도
    @Test
    void renewalPending_pastGrace_usesFreeLimit() {
        OffsetDateTime now = OffsetDateTime.now(ClockConfig.KST);
        OffsetDateTime end = now.minusHours(25);
        subscribePaid("PRO", end.minusMonths(1), end);
        activeContract("PRO", end.minusMonths(1), end);

        assertThat(usageService.charge(memberId, UsageType.CHAT, "late")).isEqualTo(FREE_LIMIT - 1);
    }

    // 플랜이 내려간 날: 이미 쓴 횟수가 새 한도보다 많으면 남은 횟수는 0이고 더 보낼 수 없다
    @Test
    void usedOverNewLimit_remainingIsZero_andChargeIs429() {
        setUsed(today(), 30);

        assertThat(usageService.getRemaining(memberId, UsageType.CHAT)).isZero();
        assertThat(errorCodeOf(() -> usageService.charge(memberId, UsageType.CHAT, "over")))
                .isEqualTo(ErrorCode.USAGE_LIMIT_EXCEEDED);
        assertThat(usedOn(today(), UsageType.CHAT)).isEqualTo(30);
    }
}
