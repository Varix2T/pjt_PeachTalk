package com.peachfive.peachtalk.subscription;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import com.peachfive.peachtalk.common.security.JwtProvider;
import com.peachfive.peachtalk.subscription.entity.AutoRenewal;
import com.peachfive.peachtalk.subscription.entity.BillingKey;
import com.peachfive.peachtalk.subscription.entity.Payment;
import com.peachfive.peachtalk.subscription.entity.PaymentRefund;
import com.peachfive.peachtalk.subscription.repository.AutoRenewalRepository;
import com.peachfive.peachtalk.subscription.repository.BillingKeyRepository;
import com.peachfive.peachtalk.subscription.repository.PaymentRefundRepository;
import com.peachfive.peachtalk.subscription.repository.PaymentRepository;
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

// 내 결제 내역(PAY-2, S15P31C109-232)을 실제 주소로 호출해 거르기·정렬·페이지·응답 모양·상태 코드를 확인한다
// 결제 데이터는 저장소로 직접 만든다. 같은 계약·회차에 승인 결제는 하나뿐이라(ux_payments_renewal_period) 회차를 늘려 가며 만든다
// @Transactional: 테스트마다 끝나면 DB는 롤백된다
@SpringBootTest
@AutoConfigureMockMvc
@Transactional
class PaymentHistoryApiTest {

    private static final OffsetDateTime BASE =
            OffsetDateTime.now(ZoneOffset.UTC).truncatedTo(ChronoUnit.MICROS).minusDays(100);
    private static final String COMPANY = "신한";
    private static final String MASKED = "53651011****333*";

    @Autowired private MockMvc mockMvc;
    @Autowired private JwtProvider jwtProvider;
    @Autowired private MemberRepository memberRepository;
    @Autowired private BillingKeyRepository billingKeyRepository;
    @Autowired private AutoRenewalRepository autoRenewalRepository;
    @Autowired private PaymentRepository paymentRepository;
    @Autowired private PaymentRefundRepository paymentRefundRepository;
    @Autowired private JdbcTemplate jdbcTemplate;
    @Autowired private EntityManager entityManager;

    private Member member;
    private AutoRenewal contract;

    @BeforeEach
    void setUp() {
        member = newMember();
        contract = newContract(member);
    }

    private Member newMember() {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        return memberRepository.saveAndFlush(new Member("payhist-" + suffix + "@example.com", "hashed",
                "p" + suffix, LocalDate.of(2001, 3, 14), null));
    }

    private AutoRenewal newContract(Member owner) {
        Long cardId = billingKeyRepository.saveAndFlush(
                new BillingKey(owner.getId(), "test-billing-key-" + UUID.randomUUID(), COMPANY, MASKED)).getId();
        return autoRenewalRepository.saveAndFlush(AutoRenewal.start(owner.getId(), "PRO", cardId, BASE, BASE.plusMonths(1)));
    }

    // 승인된 결제. 회차 1이면 첫 결제, 2 이상이면 갱신 결제
    private Payment approved(Member owner, AutoRenewal renewal, int periodNo, String planCode,
                             OffsetDateTime approvedAt, String company, String masked) {
        int amount = "MAX".equals(planCode) ? 9900 : 4900;
        Payment payment = periodNo == Payment.FIRST_PERIOD_NO
                ? new Payment(owner.getId(), "order-" + UUID.randomUUID(), "TOSS", planCode, amount)
                : Payment.renewal(owner.getId(), "renew-" + UUID.randomUUID(), "TOSS", planCode, amount,
                        renewal.getId(), periodNo, approvedAt);
        paymentRepository.saveAndFlush(payment);
        payment.approve("pk-" + UUID.randomUUID(), approvedAt, renewal.getId(), company, masked);
        return paymentRepository.saveAndFlush(payment);
    }

    private Payment approved(int periodNo, OffsetDateTime approvedAt) {
        return approved(member, contract, periodNo, "PRO", approvedAt, COMPANY, MASKED);
    }

    private String token() {
        return jwtProvider.createAccessToken(member.getId(), member.getRole().name());
    }

    private ResultActions getPayments(String query) throws Exception {
        return mockMvc.perform(get("/payments" + query).header(HttpHeaders.AUTHORIZATION, "Bearer " + token()));
    }

    // ── 응답 모양 ─────────────────────────────

    @Test
    void returnsFirstAndRenewal_newestFirst_withCardAndOrderName() throws Exception {
        Payment first = approved(1, BASE);
        Payment renewal = approved(2, BASE.plusMonths(1));

        getPayments("")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(2))
                .andExpect(jsonPath("$.items[0].paymentId").value(renewal.getId()))
                .andExpect(jsonPath("$.items[0].orderName").value("피치톡 Pro 1개월"))
                .andExpect(jsonPath("$.items[0].planCode").value("PRO"))
                .andExpect(jsonPath("$.items[0].amount").value(4900))
                .andExpect(jsonPath("$.items[0].type").value("RENEWAL"))
                .andExpect(jsonPath("$.items[0].approvedAt").isNotEmpty())
                .andExpect(jsonPath("$.items[0].card.company").value(COMPANY))
                .andExpect(jsonPath("$.items[0].card.maskedNumber").value(MASKED))
                .andExpect(jsonPath("$.items[0].card.cardId").doesNotExist())
                .andExpect(jsonPath("$.items[1].paymentId").value(first.getId()))
                .andExpect(jsonPath("$.items[1].type").value("FIRST"))
                .andExpect(jsonPath("$.page").value(0))
                .andExpect(jsonPath("$.size").value(20))
                .andExpect(jsonPath("$.hasNext").value(false));
    }

    // 승인 시각은 UTC로 저장돼도 한국 시간(+09:00)으로 응답한다. 가리키는 순간은 같다 (S15P31C109-285)
    @Test
    void approvedAt_isKst_sameInstant() throws Exception {
        approved(1, BASE);
        entityManager.clear();

        String body = getPayments("")
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();

        String approvedAt = JsonPath.read(body, "$.items[0].approvedAt");
        assertThat(approvedAt).endsWith("+09:00");
        assertThat(OffsetDateTime.parse(approvedAt).toInstant()).isEqualTo(BASE.toInstant());
    }

    @Test
    void noPayments_isEmptyItems() throws Exception {
        getPayments("")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items").isArray())
                .andExpect(jsonPath("$.items.length()").value(0))
                .andExpect(jsonPath("$.hasNext").value(false));
    }

    @Test
    void paymentWithoutCardInfo_hasNullCard() throws Exception {
        approved(member, contract, 1, "PRO", BASE, null, null);

        getPayments("")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].card").doesNotExist());
    }

    @Test
    void stoppedPlan_stillShowsOrderName() throws Exception {
        approved(member, contract, 1, "MAX", BASE, COMPANY, MASKED);
        jdbcTemplate.update("UPDATE plans SET active = false WHERE code = 'MAX'");
        entityManager.clear();

        getPayments("")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].orderName").value("피치톡 Max 1개월"));
    }

    // ── 환불 상태 (S15P31C109-385) ─────────────

    @Test
    void refundedPayment_showsRefundStatusOnly_othersHaveNone() throws Exception {
        Payment refunded = approved(1, BASE);
        Payment notRefunded = approved(2, BASE.plusMonths(1));
        PaymentRefund refund = paymentRefundRepository.saveAndFlush(PaymentRefund.request(refunded.getId(),
                member.getId(), contract.getId(), 3103, 19, 30, BASE.plusMonths(1), BASE.plusDays(10)));
        refund.complete("tx_refund_1", BASE.plusDays(10));
        paymentRefundRepository.saveAndFlush(refund);

        getPayments("")
                .andExpect(status().isOk())
                // 부분 환불해도 결제는 승인 상태라 목록에 그대로 있다
                .andExpect(jsonPath("$.items.length()").value(2))
                .andExpect(jsonPath("$.items[0].paymentId").value(notRefunded.getId()))
                .andExpect(jsonPath("$.items[0].refundStatus").doesNotExist())
                .andExpect(jsonPath("$.items[1].paymentId").value(refunded.getId()))
                .andExpect(jsonPath("$.items[1].refundStatus").value("DONE"))
                // 금액은 주지 않는다. 결제 금액은 원래대로
                .andExpect(jsonPath("$.items[1].amount").value(4900))
                .andExpect(jsonPath("$.items[1].refundAmount").doesNotExist());
    }

    @Test
    void refundInProgress_showsRequested() throws Exception {
        Payment payment = approved(1, BASE);
        paymentRefundRepository.saveAndFlush(PaymentRefund.request(payment.getId(),
                member.getId(), contract.getId(), 3103, 19, 30, BASE.plusMonths(1), BASE.plusDays(10)));

        getPayments("")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].refundStatus").value("REQUESTED"));
    }

    // ── 거르기·정렬 ───────────────────────────

    @Test
    void excludesReadyFailedCanceled_andOtherMembersPayments() throws Exception {
        Payment mine = approved(1, BASE);

        Payment ready = paymentRepository.saveAndFlush(
                new Payment(member.getId(), "order-" + UUID.randomUUID(), "TOSS", "PRO", 4900));
        Payment failed = paymentRepository.saveAndFlush(
                new Payment(member.getId(), "order-" + UUID.randomUUID(), "TOSS", "PRO", 4900));
        failed.fail("REJECT_CARD_COMPANY", "카드사에서 거절했습니다.");
        paymentRepository.saveAndFlush(failed);
        Payment canceled = paymentRepository.saveAndFlush(
                new Payment(member.getId(), "order-" + UUID.randomUUID(), "TOSS", "PRO", 4900));
        canceled.cancel("pk-" + UUID.randomUUID(), BASE.plusDays(1), COMPANY, MASKED,
                "DUPLICATE_CANCELED", "중복 결제 자동 취소");
        paymentRepository.saveAndFlush(canceled);

        Member other = newMember();
        approved(other, newContract(other), 1, "PRO", BASE.plusDays(2), COMPANY, MASKED);

        getPayments("")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(1))
                .andExpect(jsonPath("$.items[0].paymentId").value(mine.getId()));
    }

    @Test
    void sameApprovedAt_isOrderedByIdDesc() throws Exception {
        Payment older = approved(1, BASE);
        Payment newer = approved(2, BASE);

        getPayments("")
                .andExpect(jsonPath("$.items[0].paymentId").value(newer.getId()))
                .andExpect(jsonPath("$.items[1].paymentId").value(older.getId()));
    }

    // ── 페이지 ────────────────────────────────

    @Test
    void paging_hasNextUntilLastPage() throws Exception {
        for (int periodNo = 1; periodNo <= 21; periodNo++) {
            approved(periodNo, BASE.plusDays(periodNo));
        }

        getPayments("?page=0&size=20")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(20))
                .andExpect(jsonPath("$.hasNext").value(true));

        getPayments("?page=1&size=20")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(1))
                .andExpect(jsonPath("$.items[0].type").value("FIRST"))
                .andExpect(jsonPath("$.page").value(1))
                .andExpect(jsonPath("$.hasNext").value(false));
    }

    @Test
    void sizeFifty_isAllowed() throws Exception {
        getPayments("?size=50")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.size").value(50));
    }

    // ── 오류 ──────────────────────────────────

    @Test
    void outOfRangePageOrSize_is400ValidationFailed() throws Exception {
        for (String query : new String[] {"?page=-1", "?size=0", "?size=51"}) {
            getPayments(query)
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                    .andExpect(jsonPath("$.message").value("페이지 값이 올바르지 않습니다."));
        }
    }

    @Test
    void nonNumericPage_is400InvalidRequest() throws Exception {
        getPayments("?page=abc")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
    }

    @Test
    void withoutToken_is401() throws Exception {
        mockMvc.perform(get("/payments"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("UNAUTHORIZED"));
    }

    @Test
    void suspendedMember_is403() throws Exception {
        jdbcTemplate.update("UPDATE members SET status = 'SUSPENDED' WHERE id = ?", member.getId());
        entityManager.clear();

        getPayments("")
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("MEMBER_SUSPENDED"));
    }
}
