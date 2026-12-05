package com.peachfive.peachtalk.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.DocumentContext;
import com.jayway.jsonpath.JsonPath;
import com.peachfive.peachtalk.chat.entity.Conversation;
import com.peachfive.peachtalk.chat.entity.Message;
import com.peachfive.peachtalk.chat.entity.MessageEmotion;
import com.peachfive.peachtalk.chat.entity.MessageRole;
import com.peachfive.peachtalk.chat.repository.ConversationRepository;
import com.peachfive.peachtalk.chat.repository.MessageRepository;
import com.peachfive.peachtalk.common.config.ClockConfig;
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
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpHeaders;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

// 관리자 대시보드 API (S15P31C109-343)를 실제 앱 설정·로컬 DB로 확인한다. GET /api/admin/dashboard
// 로컬 DB에는 다른 데이터가 있어 숫자를 그대로 비교할 수 없다
// → 데이터를 넣기 전(before)과 넣은 뒤(after)의 대시보드를 받아 "늘어난 만큼"을 확인한다
// 자정(한국 시간) 바로 앞뒤에 돌리면 "오늘" 경계에 걸려 실패할 수 있다
// @Transactional: 테스트마다 끝나면 DB는 롤백된다
@SpringBootTest
@AutoConfigureMockMvc
@Transactional
class AdminDashboardApiTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private JwtProvider jwtProvider;
    @Autowired private MemberRepository memberRepository;
    @Autowired private ConversationRepository conversationRepository;
    @Autowired private MessageRepository messageRepository;
    @Autowired private BillingKeyRepository billingKeyRepository;
    @Autowired private AutoRenewalRepository autoRenewalRepository;
    @Autowired private PaymentRepository paymentRepository;
    @Autowired private PaymentRefundRepository paymentRefundRepository;
    @Autowired private JdbcTemplate jdbcTemplate;
    @Autowired private EntityManager entityManager;

    private String adminToken;
    private Long characterId;

    @BeforeEach
    void setUp() {
        Member admin = createMember("admin");
        jdbcTemplate.update("UPDATE members SET role = 'ADMIN' WHERE id = ?", admin.getId());
        adminToken = jwtProvider.createAccessToken(admin.getId(), "ADMIN");
        characterId = jdbcTemplate.queryForObject("SELECT id FROM characters ORDER BY id LIMIT 1", Long.class);
        entityManager.clear();
    }

    private Member createMember(String prefix) {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        return memberRepository.saveAndFlush(new Member(prefix + "-" + suffix + "@example.com",
                "hashed", prefix.charAt(0) + suffix, LocalDate.of(2001, 3, 14), null));
    }

    private DocumentContext dashboard() throws Exception {
        entityManager.flush();
        String body = mockMvc.perform(get("/admin/dashboard").header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        return JsonPath.parse(body);
    }

    private static long number(DocumentContext json, String path) {
        return json.read(path, Number.class).longValue();
    }

    // before → after 사이에 늘어난 값
    private static long added(DocumentContext before, DocumentContext after, String path) {
        return number(after, path) - number(before, path);
    }

    private static long planMembers(DocumentContext json, String planCode) {
        List<Number> found = json.read("$.subscriptions.plans[?(@.planCode == '" + planCode + "')].members");
        return found.get(0).longValue();
    }

    private long characterValue(DocumentContext json, String field) {
        List<Number> found = json.read("$.characters[?(@.characterId == " + characterId + ")]." + field);
        return found.get(0).longValue();
    }

    private void setCreatedAt(String table, Long id, String interval) {
        jdbcTemplate.update("UPDATE " + table + " SET created_at = now() - interval '" + interval + "' WHERE id = ?", id);
    }

    // ===== 회원 =====

    @Test
    void members_countByStatus_andJoinedToday() throws Exception {
        DocumentContext before = dashboard();

        createMember("today");                                    // 오늘 가입, 정상
        Member suspended = createMember("susp");                  // 오늘 가입, 이용 제한
        jdbcTemplate.update("UPDATE members SET status = 'SUSPENDED' WHERE id = ?", suspended.getId());
        Member withdrawn = createMember("gone");                  // 오늘 가입, 탈퇴
        jdbcTemplate.update(
                "UPDATE members SET status = 'WITHDRAWN', withdrawn_at = now() WHERE id = ?", withdrawn.getId());
        Member old = createMember("old");                         // 어제 가입, 정상
        setCreatedAt("members", old.getId(), "2 days");
        entityManager.clear();

        DocumentContext after = dashboard();
        // total은 탈퇴를 뺀 회원 (정상 + 이용 제한)
        assertThat(added(before, after, "$.members.total")).isEqualTo(3);
        assertThat(added(before, after, "$.members.active")).isEqualTo(2);
        assertThat(added(before, after, "$.members.suspended")).isEqualTo(1);
        assertThat(added(before, after, "$.members.withdrawn")).isEqualTo(1);
        // 오늘 가입한 사람은 지금 상태와 상관없이 센다. 이틀 전 가입은 빠진다
        assertThat(added(before, after, "$.members.joinedToday")).isEqualTo(3);
    }

    // ===== 구독·매출 =====

    @Test
    void subscriptions_countByPlan_andRevenueThisMonth() throws Exception {
        DocumentContext before = dashboard();

        Member pro = createMember("pro");
        Member max = createMember("max");
        Member ended = createMember("ended");
        createMember("free");
        AutoRenewal proContract = startContract(pro, "PRO");
        AutoRenewal maxContract = startContract(max, "MAX");
        maxContract.cancel(OffsetDateTime.now());                // 해지 예약도 기간 끝까지는 유료 이용 중
        autoRenewalRepository.saveAndFlush(maxContract);
        AutoRenewal endedContract = startContract(ended, "PRO");  // 끝난 계약은 유료로 세지 않는다
        endedContract.end(com.peachfive.peachtalk.subscription.entity.AutoRenewalEndType.PAYMENT_FAILED,
                OffsetDateTime.now());
        autoRenewalRepository.saveAndFlush(endedContract);

        approve(pro, proContract, 4900, OffsetDateTime.now());                 // 이번 달 승인
        approve(max, maxContract, 9900, OffsetDateTime.now());                 // 이번 달 승인
        approve(ended, endedContract, 4900, OffsetDateTime.now().minusDays(40)); // 지난달 이전 승인 → 제외
        paymentRepository.saveAndFlush(                                         // 결제 전 → 제외
                new Payment(pro.getId(), "order-" + UUID.randomUUID(), "TOSS", "PRO", 4900));
        entityManager.clear();

        DocumentContext after = dashboard();
        assertThat(planMembers(after, "PRO") - planMembers(before, "PRO")).isEqualTo(1);
        assertThat(planMembers(after, "MAX") - planMembers(before, "MAX")).isEqualTo(1);
        // FREE = 탈퇴하지 않은 회원 중 유료가 아닌 사람: 끝난 계약 회원 + 구독한 적 없는 회원
        assertThat(planMembers(after, "FREE") - planMembers(before, "FREE")).isEqualTo(2);
        assertThat(added(before, after, "$.subscriptions.revenueThisMonth")).isEqualTo(4900 + 9900);
        assertThat(added(before, after, "$.subscriptions.refundedThisMonth")).isZero();
    }

    // 이번 달 매출 = 이번 달 승인 − 이번 달 완료된 환불 (S15P31C109-387)
    @Test
    void revenueThisMonth_subtractsRefundsCompletedThisMonth() throws Exception {
        DocumentContext before = dashboard();

        Member done = createMember("done");
        AutoRenewal doneContract = startContract(done, "PRO");
        Payment donePayment = approve(done, doneContract, 4900, OffsetDateTime.now());
        refund(donePayment, doneContract, 3266, OffsetDateTime.now(), null);          // 이번 달 완료 → 뺀다

        Member old = createMember("old");
        AutoRenewal oldContract = startContract(old, "PRO");
        Payment oldPayment = approve(old, oldContract, 4900, OffsetDateTime.now().minusDays(70));
        refund(oldPayment, oldContract, 1000, OffsetDateTime.now().minusDays(40), null); // 지난달 이전 완료 → 제외

        Member failed = createMember("failed");
        AutoRenewal failedContract = startContract(failed, "MAX");
        Payment failedPayment = approve(failed, failedContract, 9900, OffsetDateTime.now());
        refund(failedPayment, failedContract, 6600, OffsetDateTime.now(), "REFUND_UNCONFIRMED"); // 실패 → 빼지 않는다

        Member pending = createMember("pending");
        AutoRenewal pendingContract = startContract(pending, "PRO");
        Payment pendingPayment = approve(pending, pendingContract, 4900, OffsetDateTime.now());
        paymentRefundRepository.saveAndFlush(PaymentRefund.request(pendingPayment.getId(), pending.getId(),
                pendingContract.getId(), 2000, 12, 30, OffsetDateTime.now().plusDays(12), OffsetDateTime.now())); // 처리 중 → 빼지 않는다
        entityManager.clear();

        DocumentContext after = dashboard();
        // 승인: 4900 + 9900 + 4900 (70일 전 승인은 제외), 환불: 3266만
        assertThat(added(before, after, "$.subscriptions.refundedThisMonth")).isEqualTo(3266);
        assertThat(added(before, after, "$.subscriptions.revenueThisMonth")).isEqualTo(4900 + 9900 + 4900 - 3266);
    }

    // failureCode가 있으면 실패, 없으면 completedAt에 완료
    private void refund(Payment payment, AutoRenewal contract, int amount, OffsetDateTime completedAt,
                        String failureCode) {
        PaymentRefund refund = paymentRefundRepository.saveAndFlush(PaymentRefund.request(payment.getId(),
                payment.getMemberId(), contract.getId(), amount, 20, 30, completedAt.plusDays(20), completedAt));
        if (failureCode == null) {
            refund.complete("tx-" + UUID.randomUUID(), completedAt);
        } else {
            refund.fail(failureCode, "환불 결과를 확인하지 못했습니다.", completedAt);
        }
        paymentRefundRepository.saveAndFlush(refund);
    }

    private AutoRenewal startContract(Member owner, String planCode) {
        OffsetDateTime started = OffsetDateTime.now().minusDays(1);
        Long cardId = billingKeyRepository.saveAndFlush(new BillingKey(
                owner.getId(), "test-billing-key-" + UUID.randomUUID(), "신한", "53651011****333*")).getId();
        return autoRenewalRepository.saveAndFlush(
                AutoRenewal.start(owner.getId(), planCode, cardId, started, started.plusMonths(1)));
    }

    private Payment approve(Member owner, AutoRenewal contract, int amount, OffsetDateTime approvedAt) {
        Payment payment = paymentRepository.saveAndFlush(new Payment(
                owner.getId(), "order-" + UUID.randomUUID(), "TOSS", contract.getPlanCode(), amount));
        payment.approve("pk-" + UUID.randomUUID(), approvedAt, contract.getId(), "신한", "53651011****333*");
        return paymentRepository.saveAndFlush(payment);
    }

    // ===== 대화·캐릭터별 =====

    @Test
    void chat_countsTodayMessages_andCharacterUsage() throws Exception {
        DocumentContext before = dashboard();

        Member alice = createMember("alice");
        Member bob = createMember("bob");
        Conversation aliceRoom = conversationRepository.saveAndFlush(new Conversation(alice.getId(), characterId));
        Conversation bobRoom = conversationRepository.saveAndFlush(new Conversation(bob.getId(), characterId));

        messageRepository.saveAndFlush(Message.user(aliceRoom.getId(), "안녕", "c-1"));                 // 오늘 USER
        messageRepository.saveAndFlush(
                new Message(aliceRoom.getId(), MessageRole.ASSISTANT, "반가워", MessageEmotion.HAPPY));  // 오늘 ASSISTANT
        Message blocked = Message.user(aliceRoom.getId(), "차단될 말", "c-2");                           // 오늘 USER, 차단
        blocked.block();
        messageRepository.saveAndFlush(blocked);
        messageRepository.saveAndFlush(Message.user(bobRoom.getId(), "나도 안녕", "c-3"));               // 오늘 USER (다른 회원)
        Message old = messageRepository.saveAndFlush(Message.user(aliceRoom.getId(), "예전 말", "c-4")); // 8일 전 USER
        setCreatedAt("messages", old.getId(), "8 days");
        entityManager.clear();

        DocumentContext after = dashboard();
        assertThat(added(before, after, "$.chat.userMessagesToday")).isEqualTo(3);       // 차단된 것도 보낸 메시지로 센다
        assertThat(added(before, after, "$.chat.assistantMessagesToday")).isEqualTo(1);
        assertThat(added(before, after, "$.chat.blockedMessagesToday")).isEqualTo(1);
        assertThat(added(before, after, "$.chat.activeMembersToday")).isEqualTo(2);      // 오늘 메시지를 보낸 회원 수

        assertThat(characterValue(after, "conversations") - characterValue(before, "conversations")).isEqualTo(2);
        // 최근 7일 메시지: 오늘 4개. 8일 전 것은 빠진다
        assertThat(characterValue(after, "messagesLast7Days") - characterValue(before, "messagesLast7Days"))
                .isEqualTo(4);
        assertThat(after.read("$.characters[?(@.characterId == " + characterId + ")].name", List.class)).hasSize(1);
    }

    // 숨긴 캐릭터도 목록에 남고 hidden으로 표시된다 (S15P31C109-404). 테스트 트랜잭션이라 숨김은 끝나면 되돌려진다
    @Test
    void characterUsage_keepsHiddenCharacter_withHiddenFlag() throws Exception {
        String hiddenPath = "$.characters[?(@.characterId == " + characterId + ")].hidden";
        assertThat(dashboard().read(hiddenPath, List.class)).containsExactly(false);

        jdbcTemplate.update("UPDATE characters SET hidden_at = now() WHERE id = ?", characterId);
        entityManager.clear();

        assertThat(dashboard().read(hiddenPath, List.class)).containsExactly(true);
    }

    // ===== 선제발화·음성 =====

    @Test
    void proactive_countsLast7DaysByStatus_andReplies() throws Exception {
        DocumentContext before = dashboard();

        Member fan = createMember("fan");
        Conversation room = conversationRepository.saveAndFlush(new Conversation(fan.getId(), characterId));
        Long messageId = messageRepository.saveAndFlush(
                new Message(room.getId(), MessageRole.ASSISTANT, "뭐 해?", MessageEmotion.NEUTRAL)).getId();
        insertPlan(room.getId(), "SENT", messageId, true, "0 days");      // 보냄, 답장 받음
        insertPlan(room.getId(), "SENT", messageId, false, "1 day");      // 보냄, 답장 없음
        insertPlan(room.getId(), "SKIPPED", null, false, "2 days");       // 할 말 없어 건너뜀
        insertPlan(room.getId(), "CANCELED", null, false, "3 days");      // 취소
        insertPlan(room.getId(), "SENT", messageId, true, "10 days");     // 10일 전 → 제외

        DocumentContext after = dashboard();
        assertThat(added(before, after, "$.proactive.sentLast7Days")).isEqualTo(2);
        assertThat(added(before, after, "$.proactive.repliedLast7Days")).isEqualTo(1);
        assertThat(added(before, after, "$.proactive.skippedLast7Days")).isEqualTo(1);
        assertThat(added(before, after, "$.proactive.canceledLast7Days")).isEqualTo(1);

        // 답장 비율 = 답장 받은 수 / 보낸 수 (소수). 보낸 게 있으므로 null이 아니다
        double sent = number(after, "$.proactive.sentLast7Days");
        double replied = number(after, "$.proactive.repliedLast7Days");
        assertThat(after.read("$.proactive.replyRate", Double.class))
                .isCloseTo(replied / sent, org.assertj.core.data.Offset.offset(0.0001));
    }

    private void insertPlan(Long conversationId, String status, Long sentMessageId, boolean replied, String ago) {
        jdbcTemplate.update("INSERT INTO proactive_plans (conversation_id, send_at, status, trigger_type, "
                + "sent_message_id, replied) VALUES (?, now() - interval '" + ago + "', ?, 'IDLE', ?, ?)",
                conversationId, status, sentMessageId, replied);
    }

    @Test
    void voice_sumsTodayTtsUsage() throws Exception {
        DocumentContext before = dashboard();

        Member listener = createMember("tts");
        LocalDate today = LocalDate.now(ClockConfig.KST);
        String insert = "INSERT INTO daily_usages (member_id, usage_date, usage_type, used_count) VALUES (?, ?, ?, ?)";
        jdbcTemplate.update(insert, listener.getId(), today, "TTS", 3);
        jdbcTemplate.update(insert, listener.getId(), today, "CHAT", 10);             // 음성이 아님 → 제외
        jdbcTemplate.update(insert, listener.getId(), today.minusDays(1), "TTS", 5);  // 어제 → 제외

        assertThat(added(before, dashboard(), "$.voice.ttsToday")).isEqualTo(3);
    }

    // ===== 응답 모양·권한 =====

    @Test
    void response_hasAllSections() throws Exception {
        mockMvc.perform(get("/admin/dashboard").header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.generatedAt").exists())
                .andExpect(jsonPath("$.members.total").isNumber())
                // 플랜은 plans 테이블에 있는 것이 그대로 나온다 (코드에 플랜 이름을 적어 두지 않는다)
                .andExpect(jsonPath("$.subscriptions.plans[?(@.planCode == 'FREE')]").exists())
                .andExpect(jsonPath("$.subscriptions.plans[?(@.planCode == 'PRO')]").exists())
                .andExpect(jsonPath("$.subscriptions.plans[?(@.planCode == 'MAX')]").exists())
                .andExpect(jsonPath("$.subscriptions.revenueThisMonth").isNumber())
                .andExpect(jsonPath("$.subscriptions.refundedThisMonth").isNumber())
                .andExpect(jsonPath("$.chat.userMessagesToday").isNumber())
                .andExpect(jsonPath("$.characters").isArray())
                .andExpect(jsonPath("$.characters[0].name").isString())
                .andExpect(jsonPath("$.proactive.sentLast7Days").isNumber())
                .andExpect(jsonPath("$.voice.ttsToday").isNumber());
    }

    @Test
    void memberToken_returns_403() throws Exception {
        Member member = createMember("member");
        String memberToken = jwtProvider.createAccessToken(member.getId(), "MEMBER");

        mockMvc.perform(get("/admin/dashboard").header(HttpHeaders.AUTHORIZATION, "Bearer " + memberToken))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("ADMIN_REQUIRED"));
    }

    @Test
    void withoutToken_returns_401() throws Exception {
        mockMvc.perform(get("/admin/dashboard"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("UNAUTHORIZED"));
    }
}
