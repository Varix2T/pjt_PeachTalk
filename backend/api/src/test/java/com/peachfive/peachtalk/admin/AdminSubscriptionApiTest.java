package com.peachfive.peachtalk.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.peachfive.peachtalk.admin.dto.AdminEmailMask;
import com.peachfive.peachtalk.common.security.JwtProvider;
import com.peachfive.peachtalk.subscription.entity.AutoRenewal;
import com.peachfive.peachtalk.subscription.entity.AutoRenewalEndType;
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

// 관리자 구독·결제 현황 API (S15P31C109-342)를 실제 앱 설정·로컬 DB로 확인한다
// GET /api/admin/subscriptions, GET /api/admin/payments(결제의 환불 표시·환불 상태 필터는 387). 읽기 전용이다
// 로컬 DB에 다른 구독·결제가 있을 수 있다. 이 테스트가 만든 행은 가장 최근이라 첫 쪽에 나오므로 ID로 찾아 확인한다
// @Transactional: 테스트마다 끝나면 DB는 롤백된다
@SpringBootTest
@AutoConfigureMockMvc
@Transactional
class AdminSubscriptionApiTest {

    private static final OffsetDateTime STARTED =
            OffsetDateTime.now(ZoneOffset.UTC).truncatedTo(ChronoUnit.MICROS).minusDays(10);

    @Autowired private MockMvc mockMvc;
    @Autowired private JwtProvider jwtProvider;
    @Autowired private MemberRepository memberRepository;
    @Autowired private BillingKeyRepository billingKeyRepository;
    @Autowired private AutoRenewalRepository autoRenewalRepository;
    @Autowired private PaymentRepository paymentRepository;
    @Autowired private PaymentRefundRepository paymentRefundRepository;
    @Autowired private JdbcTemplate jdbcTemplate;
    @Autowired private EntityManager entityManager;

    private String adminToken;
    private Member proMember;
    private Member maxMember;
    private Member endedMember;
    private AutoRenewal activeContract;      // PRO, 자동 갱신 중
    private AutoRenewal canceledContract;    // MAX, 해지 예약
    private AutoRenewal endedContract;       // PRO, 결제 실패로 종료
    private Payment approvedPayment;         // proMember 첫 결제 승인
    private Payment failedPayment;           // endedMember 갱신 결제 실패
    private Payment readyPayment;            // maxMember가 주문만 만들고 결제하지 않음

    @BeforeEach
    void setUp() {
        Member admin = createMember("admin");
        jdbcTemplate.update("UPDATE members SET role = 'ADMIN' WHERE id = ?", admin.getId());
        adminToken = jwtProvider.createAccessToken(admin.getId(), "ADMIN");
        proMember = createMember("pro");
        maxMember = createMember("max");
        endedMember = createMember("ended");

        endedContract = startContract(endedMember, "PRO");
        endedContract.end(AutoRenewalEndType.PAYMENT_FAILED, STARTED.plusDays(1));
        autoRenewalRepository.saveAndFlush(endedContract);

        activeContract = startContract(proMember, "PRO");

        canceledContract = startContract(maxMember, "MAX");
        canceledContract.cancel(STARTED.plusDays(2));
        autoRenewalRepository.saveAndFlush(canceledContract);

        approvedPayment = paymentRepository.saveAndFlush(
                new Payment(proMember.getId(), "order-" + UUID.randomUUID(), "TOSS", "PRO", 4900));
        approvedPayment.approve("pk-secret-" + UUID.randomUUID(), STARTED, activeContract.getId(),
                "신한", "53651011****333*");
        paymentRepository.saveAndFlush(approvedPayment);

        failedPayment = paymentRepository.saveAndFlush(Payment.renewal(endedMember.getId(),
                "renew-" + UUID.randomUUID(), "TOSS", "PRO", 4900, endedContract.getId(), 2, STARTED.plusDays(1)));
        failedPayment.fail("CARD_DECLINED", "잔액이 부족합니다.");
        paymentRepository.saveAndFlush(failedPayment);

        readyPayment = paymentRepository.saveAndFlush(
                new Payment(maxMember.getId(), "order-" + UUID.randomUUID(), "TOSS", "MAX", 9900));
        entityManager.clear();
    }

    private Member createMember(String prefix) {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        return memberRepository.saveAndFlush(new Member(prefix + "-" + suffix + "@example.com",
                "hashed", prefix.charAt(0) + suffix, LocalDate.of(2001, 3, 14), null));
    }

    private AutoRenewal startContract(Member owner, String planCode) {
        Long cardId = billingKeyRepository.saveAndFlush(new BillingKey(
                owner.getId(), "test-billing-key-" + UUID.randomUUID(), "신한", "53651011****333*")).getId();
        return autoRenewalRepository.saveAndFlush(
                AutoRenewal.start(owner.getId(), planCode, cardId, STARTED, STARTED.plusMonths(1)));
    }

    private ResultActions getAdmin(String path) throws Exception {
        return mockMvc.perform(get(path).header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken));
    }

    private static String byId(Long id) {
        return "$.items[?(@.id == " + id + ")]";
    }

    // ===== 구독 =====

    @Test
    void subscriptions_default_showsLiveContractsNewestFirst() throws Exception {
        getAdmin("/admin/subscriptions")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.page").value(0))
                .andExpect(jsonPath("$.size").value(20))
                // 가장 최근에 시작한 계약이 먼저 (id 내림차순)
                .andExpect(jsonPath("$.items[0].id").value(canceledContract.getId()))
                .andExpect(jsonPath("$.items[1].id").value(activeContract.getId()))
                // 끝난 계약은 기본 목록에 나오지 않는다
                .andExpect(jsonPath(byId(endedContract.getId()), hasSize(0)))
                .andExpect(jsonPath("$.items[1].memberId").value(proMember.getId()))
                .andExpect(jsonPath("$.items[1].memberEmail").value(AdminEmailMask.mask(proMember.getEmail())))
                .andExpect(jsonPath("$.items[1].memberNickname").value(proMember.getNickname()))
                .andExpect(jsonPath("$.items[1].planCode").value("PRO"))
                .andExpect(jsonPath("$.items[1].status").value("ACTIVE"))
                .andExpect(jsonPath("$.items[1].currentPeriodNo").value(1))
                .andExpect(jsonPath("$.items[1].startedAt").exists())
                .andExpect(jsonPath("$.items[1].currentPeriodEnd").exists())
                .andExpect(jsonPath("$.items[1].canceledAt").isEmpty())
                .andExpect(jsonPath("$.items[0].planCode").value("MAX"))
                .andExpect(jsonPath("$.items[0].status").value("CANCEL_SCHEDULED"))
                .andExpect(jsonPath("$.items[0].canceledAt").exists())
                // 빌링키(카드로 결제할 수 있는 열쇠)와 그 ID는 내보내지 않는다
                .andExpect(jsonPath("$.items[0].billingKeyId").doesNotExist())
                .andExpect(jsonPath("$.items[0].billingKey").doesNotExist());

        Long liveCount = jdbcTemplate.queryForObject(
                "SELECT count(*) FROM auto_renewals WHERE status <> 'ENDED'", Long.class);
        getAdmin("/admin/subscriptions").andExpect(jsonPath("$.totalElements").value(liveCount));
    }

    @Test
    void subscriptions_statusFilter() throws Exception {
        getAdmin("/admin/subscriptions?status=ENDED")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].id").value(endedContract.getId()))
                .andExpect(jsonPath("$.items[0].status").value("ENDED"))
                .andExpect(jsonPath("$.items[0].endType").value("PAYMENT_FAILED"))
                .andExpect(jsonPath("$.items[0].endedAt").exists())
                .andExpect(jsonPath(byId(activeContract.getId()), hasSize(0)));

        getAdmin("/admin/subscriptions?status=CANCEL_SCHEDULED")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].id").value(canceledContract.getId()))
                .andExpect(jsonPath(byId(activeContract.getId()), hasSize(0)));

        getAdmin("/admin/subscriptions?status=ACTIVE")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].id").value(activeContract.getId()))
                .andExpect(jsonPath(byId(canceledContract.getId()), hasSize(0)));
    }

    // 즉시 해지로 끝난 계약은 endType TERMINATED로 나온다 (S15P31C109-387)
    @Test
    void subscriptions_terminatedContract_showsEndType() throws Exception {
        AutoRenewal terminated = startContract(createMember("term"), "MAX");
        terminated.end(AutoRenewalEndType.TERMINATED, STARTED.plusDays(3));
        autoRenewalRepository.saveAndFlush(terminated);
        entityManager.clear();

        getAdmin("/admin/subscriptions?status=ENDED")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].id").value(terminated.getId()))
                .andExpect(jsonPath("$.items[0].status").value("ENDED"))
                .andExpect(jsonPath("$.items[0].endType").value("TERMINATED"))
                .andExpect(jsonPath("$.items[0].endedAt").exists());
        // 끝난 계약이라 기본 목록(이용 중)에는 나오지 않는다
        getAdmin("/admin/subscriptions")
                .andExpect(jsonPath(byId(terminated.getId()), hasSize(0)));
    }

    @Test
    void subscriptions_pagination() throws Exception {
        getAdmin("/admin/subscriptions?size=1&page=0")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items", hasSize(1)))
                .andExpect(jsonPath("$.items[0].id").value(canceledContract.getId()));
        getAdmin("/admin/subscriptions?size=1&page=1")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items", hasSize(1)))
                .andExpect(jsonPath("$.items[0].id").value(activeContract.getId()));
    }

    @Test
    void subscriptions_invalidPageOrSizeOrStatus_returns_400() throws Exception {
        getAdmin("/admin/subscriptions?page=-1").andExpect(status().isBadRequest());
        getAdmin("/admin/subscriptions?size=0").andExpect(status().isBadRequest());
        getAdmin("/admin/subscriptions?size=101").andExpect(status().isBadRequest());
        getAdmin("/admin/subscriptions?status=PAUSED").andExpect(status().isBadRequest());
    }

    // ===== 결제 =====

    @Test
    void payments_default_showsAllStatusesNewestFirst_withoutSensitiveValues() throws Exception {
        getAdmin("/admin/payments")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.page").value(0))
                .andExpect(jsonPath("$.size").value(20))
                // 최근에 만든 결제가 먼저 (id 내림차순)
                .andExpect(jsonPath("$.items[0].id").value(readyPayment.getId()))
                .andExpect(jsonPath("$.items[0].status").value("READY"))
                .andExpect(jsonPath("$.items[0].amount").value(9900))
                .andExpect(jsonPath("$.items[0].approvedAt").isEmpty())
                .andExpect(jsonPath("$.items[1].id").value(failedPayment.getId()))
                .andExpect(jsonPath("$.items[1].status").value("FAILED"))
                .andExpect(jsonPath("$.items[1].periodNo").value(2))
                .andExpect(jsonPath("$.items[1].failureCode").value("CARD_DECLINED"))
                .andExpect(jsonPath("$.items[1].failureMessage").value("잔액이 부족합니다."))
                .andExpect(jsonPath("$.items[2].id").value(approvedPayment.getId()))
                .andExpect(jsonPath("$.items[2].status").value("APPROVED"))
                .andExpect(jsonPath("$.items[2].memberId").value(proMember.getId()))
                .andExpect(jsonPath("$.items[2].memberEmail").value(AdminEmailMask.mask(proMember.getEmail())))
                .andExpect(jsonPath("$.items[2].memberNickname").value(proMember.getNickname()))
                .andExpect(jsonPath("$.items[2].orderId").value(approvedPayment.getOrderId()))
                .andExpect(jsonPath("$.items[2].provider").value("TOSS"))
                .andExpect(jsonPath("$.items[2].planCode").value("PRO"))
                .andExpect(jsonPath("$.items[2].amount").value(4900))
                .andExpect(jsonPath("$.items[2].periodNo").value(1))
                .andExpect(jsonPath("$.items[2].approvedAt").exists())
                // PG 거래 키와 카드 정보는 내보내지 않는다
                .andExpect(jsonPath("$.items[2].providerPaymentKey").doesNotExist())
                .andExpect(jsonPath("$.items[2].cardCompany").doesNotExist())
                .andExpect(jsonPath("$.items[2].cardMaskedNumber").doesNotExist());

        Long count = jdbcTemplate.queryForObject("SELECT count(*) FROM payments", Long.class);
        getAdmin("/admin/payments").andExpect(jsonPath("$.totalElements").value(count));
    }

    @Test
    void payments_statusFilter() throws Exception {
        getAdmin("/admin/payments?status=FAILED")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].id").value(failedPayment.getId()))
                .andExpect(jsonPath(byId(approvedPayment.getId()), hasSize(0)))
                .andExpect(jsonPath(byId(readyPayment.getId()), hasSize(0)));

        getAdmin("/admin/payments?status=APPROVED")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].id").value(approvedPayment.getId()))
                .andExpect(jsonPath(byId(failedPayment.getId()), hasSize(0)));
    }

    // ===== 결제의 환불 (S15P31C109-387) =====

    // 승인 결제에 즉시 해지 환불 기록을 붙인다. failureCode가 있으면 실패, 없으면 완료
    private PaymentRefund refund(Payment payment, AutoRenewal contract, int amount, String failureCode) {
        PaymentRefund refund = paymentRefundRepository.saveAndFlush(PaymentRefund.request(payment.getId(),
                payment.getMemberId(), contract.getId(), amount, 20, 30, STARTED.plusMonths(1), STARTED.plusDays(10)));
        if (failureCode == null) {
            refund.complete("tx-secret-" + UUID.randomUUID(), STARTED.plusDays(10));
        } else {
            refund.fail(failureCode, "환불 결과를 확인하지 못했습니다.", STARTED.plusDays(24));
        }
        PaymentRefund saved = paymentRefundRepository.saveAndFlush(refund);
        entityManager.clear();
        return saved;
    }

    // canceledContract(maxMember)의 승인 결제를 하나 더 만든다. setUp의 결제들보다 나중이라 목록 맨 앞에 온다
    private Payment approvedMaxPayment() {
        Payment payment = paymentRepository.saveAndFlush(
                new Payment(maxMember.getId(), "order-" + UUID.randomUUID(), "TOSS", "MAX", 9900));
        payment.approve("pk-secret-" + UUID.randomUUID(), STARTED, canceledContract.getId(),
                "신한", "53651011****333*");
        return paymentRepository.saveAndFlush(payment);
    }

    @Test
    void payments_showRefund_orNullWithoutOne() throws Exception {
        refund(approvedPayment, activeContract, 3266, null);

        getAdmin("/admin/payments")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[2].id").value(approvedPayment.getId()))
                // 부분 취소라 결제 상태는 APPROVED, 금액도 원래 결제 금액 그대로
                .andExpect(jsonPath("$.items[2].status").value("APPROVED"))
                .andExpect(jsonPath("$.items[2].amount").value(4900))
                .andExpect(jsonPath("$.items[2].refund.status").value("DONE"))
                .andExpect(jsonPath("$.items[2].refund.amount").value(3266))
                .andExpect(jsonPath("$.items[2].refund.failureCode").isEmpty())
                .andExpect(jsonPath("$.items[2].refund.requestedAt").exists())
                .andExpect(jsonPath("$.items[2].refund.completedAt").exists())
                // 토스 멱등키·거래 키는 내보내지 않는다
                .andExpect(jsonPath("$.items[2].refund.idempotencyKey").doesNotExist())
                .andExpect(jsonPath("$.items[2].refund.providerTransactionKey").doesNotExist())
                // 환불이 없는 결제는 null
                .andExpect(jsonPath("$.items[0].refund").isEmpty())
                .andExpect(jsonPath("$.items[1].refund").isEmpty());
    }

    @Test
    void payments_showFailedRefundWithReason() throws Exception {
        Payment payment = approvedMaxPayment();
        refund(payment, canceledContract, 6600, "REFUND_UNCONFIRMED");

        getAdmin("/admin/payments")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].id").value(payment.getId()))
                .andExpect(jsonPath("$.items[0].refund.status").value("FAILED"))
                .andExpect(jsonPath("$.items[0].refund.amount").value(6600))
                .andExpect(jsonPath("$.items[0].refund.failureCode").value("REFUND_UNCONFIRMED"))
                .andExpect(jsonPath("$.items[0].refund.failureMessage").value("환불 결과를 확인하지 못했습니다."))
                .andExpect(jsonPath("$.items[0].refund.completedAt").exists());
    }

    @Test
    void payments_refundStatusFilter() throws Exception {
        refund(approvedPayment, activeContract, 3266, null);
        Payment failedRefundPayment = approvedMaxPayment();
        refund(failedRefundPayment, canceledContract, 6600, "REFUND_UNCONFIRMED");

        // 환불 실패만: 환불 없는 결제·환불 완료 결제는 빠진다
        Long failedCount = jdbcTemplate.queryForObject(
                "SELECT count(*) FROM payment_refunds WHERE status = 'FAILED'", Long.class);
        getAdmin("/admin/payments?refundStatus=FAILED")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].id").value(failedRefundPayment.getId()))
                .andExpect(jsonPath("$.items[0].refund.status").value("FAILED"))
                .andExpect(jsonPath(byId(approvedPayment.getId()), hasSize(0)))
                .andExpect(jsonPath(byId(readyPayment.getId()), hasSize(0)))
                .andExpect(jsonPath("$.totalElements").value(failedCount));

        // 결제 상태와 함께 주면 둘 다 맞는 결제만
        getAdmin("/admin/payments?status=APPROVED&refundStatus=DONE")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].id").value(approvedPayment.getId()))
                .andExpect(jsonPath(byId(failedRefundPayment.getId()), hasSize(0)));
        getAdmin("/admin/payments?status=FAILED&refundStatus=DONE")
                .andExpect(status().isOk())
                .andExpect(jsonPath(byId(approvedPayment.getId()), hasSize(0)))
                .andExpect(jsonPath(byId(failedPayment.getId()), hasSize(0)));
    }

    @Test
    void payments_invalidRefundStatus_returns_400() throws Exception {
        getAdmin("/admin/payments?refundStatus=REFUNDED").andExpect(status().isBadRequest());
    }

    @Test
    void payments_pagination() throws Exception {
        getAdmin("/admin/payments?size=2&page=0")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items", hasSize(2)))
                .andExpect(jsonPath("$.items[0].id").value(readyPayment.getId()));
        getAdmin("/admin/payments?size=2&page=1")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].id").value(approvedPayment.getId()));
    }

    @Test
    void payments_invalidPageOrSizeOrStatus_returns_400() throws Exception {
        getAdmin("/admin/payments?page=-1").andExpect(status().isBadRequest());
        getAdmin("/admin/payments?size=0").andExpect(status().isBadRequest());
        getAdmin("/admin/payments?size=101").andExpect(status().isBadRequest());
        getAdmin("/admin/payments?status=REFUNDED").andExpect(status().isBadRequest());
    }

    // ===== 읽기 전용·권한 =====

    @Test
    void reading_doesNotChangeAnything() throws Exception {
        getAdmin("/admin/subscriptions").andExpect(status().isOk());
        getAdmin("/admin/payments").andExpect(status().isOk());

        entityManager.flush();
        assertThat(jdbcTemplate.queryForObject(
                "SELECT status FROM auto_renewals WHERE id = ?", String.class, activeContract.getId()))
                .isEqualTo("ACTIVE");
        assertThat(jdbcTemplate.queryForObject(
                "SELECT status FROM payments WHERE id = ?", String.class, readyPayment.getId()))
                .isEqualTo("READY");
    }

    @Test
    void memberToken_returns_403() throws Exception {
        String memberToken = jwtProvider.createAccessToken(proMember.getId(), "MEMBER");

        mockMvc.perform(get("/admin/subscriptions").header(HttpHeaders.AUTHORIZATION, "Bearer " + memberToken))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("ADMIN_REQUIRED"));
        mockMvc.perform(get("/admin/payments").header(HttpHeaders.AUTHORIZATION, "Bearer " + memberToken))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("ADMIN_REQUIRED"));
    }

    @Test
    void withoutToken_returns_401() throws Exception {
        mockMvc.perform(get("/admin/payments"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("UNAUTHORIZED"));
    }
}
