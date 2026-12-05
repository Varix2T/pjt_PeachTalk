package com.peachfive.peachtalk.subscription;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.peachfive.peachtalk.common.security.JwtProvider;
import com.peachfive.peachtalk.subscription.entity.AutoRenewal;
import com.peachfive.peachtalk.subscription.entity.AutoRenewalStatus;
import com.peachfive.peachtalk.subscription.entity.BillingKey;
import com.peachfive.peachtalk.subscription.entity.Payment;
import com.peachfive.peachtalk.subscription.entity.PaymentCustomer;
import com.peachfive.peachtalk.subscription.entity.Subscription;
import com.peachfive.peachtalk.subscription.repository.AutoRenewalRepository;
import com.peachfive.peachtalk.subscription.repository.BillingKeyRepository;
import com.peachfive.peachtalk.subscription.repository.PaymentCustomerRepository;
import com.peachfive.peachtalk.subscription.repository.PaymentRefundRepository;
import com.peachfive.peachtalk.subscription.repository.PaymentRepository;
import com.peachfive.peachtalk.subscription.repository.SubscriptionRepository;
import com.peachfive.peachtalk.subscription.service.RefundCalculator;
import com.peachfive.peachtalk.subscription.service.SubscriptionPeriods;
import com.peachfive.peachtalk.user.entity.Member;
import com.peachfive.peachtalk.user.repository.MemberRepository;
import jakarta.persistence.EntityManager;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpHeaders;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.annotation.Transactional;

// 즉시 해지 환불 미리보기(SUB-7, S15P31C109-385)를 실제 주소로 호출해 응답 모양·오류 코드를 확인한다
// 계산 경계는 RefundCalculatorTest에서 보고, 여기서는 이용 기간·결제를 제대로 골라 계산하는지만 본다
// @Transactional: 테스트마다 끝나면 DB는 롤백된다
@SpringBootTest
@AutoConfigureMockMvc
@Transactional
class SubscriptionTerminatePreviewApiTest {

    private static final OffsetDateTime NOW = OffsetDateTime.now(ZoneOffset.UTC).truncatedTo(ChronoUnit.MICROS);
    private static final int PRO_PRICE = 4900;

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
    @Autowired private EntityManager entityManager;

    private Member member;

    @BeforeEach
    void setUp() {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        member = memberRepository.saveAndFlush(new Member("termprev-" + suffix + "@example.com", "hashed",
                "p" + suffix, LocalDate.of(2001, 3, 14), null));
        subscriptionRepository.saveAndFlush(Subscription.free(member.getId()));
        paymentCustomerRepository.saveAndFlush(PaymentCustomer.issue(member.getId()));
    }

    // 승인된 첫 결제로 시작한 Pro 계약. 기간은 결제한 한국 날짜 0시 ~ 한 달 뒤 (구독 시작과 같은 계산)
    private AutoRenewal subscribePro(OffsetDateTime paidAt) {
        OffsetDateTime start = SubscriptionPeriods.startOfPaidDay(paidAt);
        OffsetDateTime end = SubscriptionPeriods.oneMonthAfter(start);
        BillingKey card = billingKeyRepository.saveAndFlush(new BillingKey(member.getId(),
                "test-billing-key-" + UUID.randomUUID(), "신한", "53651011****333*"));
        AutoRenewal contract = autoRenewalRepository.saveAndFlush(
                AutoRenewal.start(member.getId(), "PRO", card.getId(), start, end));
        Payment payment = paymentRepository.saveAndFlush(new Payment(member.getId(),
                "ord_" + UUID.randomUUID().toString().replace("-", ""), "FAKE", "PRO", PRO_PRICE));
        payment.approve("fake_pay_" + UUID.randomUUID(), paidAt, contract.getId(), "신한", "53651011****333*");
        paymentRepository.saveAndFlush(payment);
        subscriptionRepository.saveAndFlush(Subscription.paid(member.getId(), "PRO", payment.getId(), start, end));
        entityManager.clear();
        return contract;
    }

    private String token() {
        return jwtProvider.createAccessToken(member.getId(), member.getRole().name());
    }

    private ResultActions preview() throws Exception {
        return mockMvc.perform(get("/subscriptions/me/terminate/preview")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token()));
    }

    @Test
    void preview_midPeriod_returnsRemainingDaysRefund_andChangesNothing() throws Exception {
        OffsetDateTime paidAt = NOW.minusDays(10);
        AutoRenewal contract = subscribePro(paidAt);
        OffsetDateTime start = SubscriptionPeriods.startOfPaidDay(paidAt);
        RefundCalculator.Quote expected = RefundCalculator.quote(PRO_PRICE, start,
                SubscriptionPeriods.oneMonthAfter(start), OffsetDateTime.now());

        preview()
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.planCode").value("PRO"))
                .andExpect(jsonPath("$.paidAmount").value(PRO_PRICE))
                // 한국 시간으로 내보낸다 (예: 2026-11-03T00:00:00+09:00)
                .andExpect(jsonPath("$.periodStartedAt").value(
                        start.format(java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ssXXX"))))
                .andExpect(jsonPath("$.totalDays").value(expected.totalDays()))
                .andExpect(jsonPath("$.remainingDays").value(expected.remainingDays()))
                .andExpect(jsonPath("$.refundAmount").value(expected.refundAmount()));

        assertThat(expected.refundAmount()).isPositive();
        // 계산만 한다: 계약·환불 기록 그대로
        assertThat(autoRenewalRepository.findById(contract.getId()).orElseThrow().getStatus())
                .isEqualTo(AutoRenewalStatus.ACTIVE);
        assertThat(paymentRefundRepository.findAll()).noneMatch(r -> r.getMemberId().equals(member.getId()));
    }

    @Test
    void preview_cancelScheduledContract_isAlsoRefundable() throws Exception {
        AutoRenewal contract = subscribePro(NOW.minusDays(3));
        AutoRenewal loaded = autoRenewalRepository.findById(contract.getId()).orElseThrow();
        loaded.cancel(NOW.minusDays(1));
        autoRenewalRepository.saveAndFlush(loaded);

        preview()
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.planCode").value("PRO"))
                .andExpect(jsonPath("$.refundAmount").value(org.hamcrest.Matchers.greaterThan(0)));
    }

    @Test
    void preview_waitingForRenewal_hasNoRefund() throws Exception {
        // 기간이 끝났는데 갱신 결제가 아직 반영되지 않은 ACTIVE 계약 (299)
        subscribePro(NOW.minusMonths(1).minusDays(2));

        preview()
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.remainingDays").value(0))
                .andExpect(jsonPath("$.refundAmount").value(0));
    }

    @Test
    void preview_withoutContract_is409NoPaidSubscription() throws Exception {
        preview()
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("NO_PAID_SUBSCRIPTION"))
                .andExpect(jsonPath("$.message").value("이용 중인 유료 구독이 없습니다."));
    }

    @Test
    void preview_withoutToken_is401() throws Exception {
        mockMvc.perform(get("/subscriptions/me/terminate/preview"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("UNAUTHORIZED"));
    }

    @Test
    void preview_suspendedMember_is403() throws Exception {
        subscribePro(NOW.minusDays(3));
        jdbcTemplate.update("UPDATE members SET status = 'SUSPENDED' WHERE id = ?", member.getId());
        entityManager.clear();

        preview()
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("MEMBER_SUSPENDED"));
    }
}
