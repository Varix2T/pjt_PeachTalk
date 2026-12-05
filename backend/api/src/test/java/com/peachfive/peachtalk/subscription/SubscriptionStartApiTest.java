package com.peachfive.peachtalk.subscription;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.endsWith;
import static org.hamcrest.Matchers.matchesPattern;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import com.peachfive.peachtalk.common.security.JwtProvider;
import com.peachfive.peachtalk.subscription.dto.IssuedCard;
import com.peachfive.peachtalk.subscription.entity.BillingKey;
import com.peachfive.peachtalk.subscription.entity.Subscription;
import com.peachfive.peachtalk.subscription.repository.BillingKeyRepository;
import com.peachfive.peachtalk.subscription.repository.SubscriptionRepository;
import com.peachfive.peachtalk.subscription.service.FakePaymentGateway;
import com.peachfive.peachtalk.subscription.service.FakePaymentGateway.NextCall;
import com.peachfive.peachtalk.user.entity.Member;
import com.peachfive.peachtalk.user.repository.MemberRepository;
import jakarta.persistence.EntityManager;
import java.time.LocalDate;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.annotation.Transactional;

// 결제 주문(PAY-1)·구독 시작(SUB-4)을 실제 주소로 호출해 응답 모양·오류 코드·로그를 확인한다
// 결제는 가짜 연결부. Access Token은 JwtProvider로 직접 만든다
// @Transactional: 테스트마다 끝나면 DB는 롤백된다
@SpringBootTest
@AutoConfigureMockMvc
@Transactional
@ExtendWith(OutputCaptureExtension.class)
class SubscriptionStartApiTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private JwtProvider jwtProvider;
    @Autowired private FakePaymentGateway fakeGateway;
    @Autowired private MemberRepository memberRepository;
    @Autowired private SubscriptionRepository subscriptionRepository;
    @Autowired private BillingKeyRepository billingKeyRepository;
    @Autowired private JdbcTemplate jdbcTemplate;
    @Autowired private EntityManager entityManager;

    private Member member;
    private String authKey;

    @BeforeEach
    void setUp() {
        fakeGateway.reset();
        member = newMember();
        authKey = "test-auth-key-" + UUID.randomUUID();
    }

    private Member newMember() {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        Member saved = memberRepository.saveAndFlush(new Member("payapi-" + suffix + "@example.com", "hashed",
                "q" + suffix, LocalDate.of(2001, 3, 14), null));
        subscriptionRepository.saveAndFlush(Subscription.free(saved.getId()));
        return saved;
    }

    private String token(Member who) {
        return jwtProvider.createAccessToken(who.getId(), who.getRole().name());
    }

    private ResultActions postJson(String path, Member who, String json) throws Exception {
        return mockMvc.perform(post(path)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token(who))
                .contentType(MediaType.APPLICATION_JSON)
                .content(json));
    }

    private ResultActions createOrder(Member who, String planCode) throws Exception {
        return postJson("/payments/orders", who, "{\"planCode\":\"" + planCode + "\"}");
    }

    // 주문을 만들고 응답의 orderId·customerKey를 꺼낸다
    private String[] orderFor(Member who) throws Exception {
        String body = createOrder(who, "PRO").andReturn().getResponse().getContentAsString();
        return new String[] {JsonPath.read(body, "$.orderId"), JsonPath.read(body, "$.customerKey")};
    }

    private ResultActions startWithNewCard(Member who, String orderId, String customerKey) throws Exception {
        return postJson("/subscriptions", who, "{\"orderId\":\"" + orderId + "\",\"customerKey\":\"" + customerKey
                + "\",\"authKey\":\"" + authKey + "\"}");
    }

    private ResultActions startWithSavedCard(Member who, String orderId, Long cardId) throws Exception {
        return postJson("/subscriptions", who, "{\"orderId\":\"" + orderId + "\",\"cardId\":" + cardId + "}");
    }

    private void changeStatus(String sql) {
        jdbcTemplate.update(sql, member.getId());
        entityManager.clear();
    }

    // ── PAY-1 POST /api/payments/orders ──────────────

    @Test
    void order_returnsOrderInfo() throws Exception {
        createOrder(member, "PRO")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.orderId").value(matchesPattern("ord_\\d{8}_[0-9a-f]{12}")))
                .andExpect(jsonPath("$.orderName").value("피치톡 Pro 1개월"))
                .andExpect(jsonPath("$.planCode").value("PRO"))
                .andExpect(jsonPath("$.amount").value(4900))
                .andExpect(jsonPath("$.customerKey").isNotEmpty());
    }

    @Test
    void order_withoutPlanCode_is400() throws Exception {
        postJson("/payments/orders", member, "{}")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.message").value("플랜을 선택해 주세요."));
    }

    @Test
    void order_freePlan_is400() throws Exception {
        createOrder(member, "FREE")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.message").value("Free 플랜은 결제할 수 없습니다."));
    }

    @Test
    void order_unknownPlan_is404() throws Exception {
        createOrder(member, "NOPE")
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("PLAN_NOT_FOUND"));
    }

    @Test
    void order_withoutToken_is401() throws Exception {
        mockMvc.perform(post("/payments/orders").contentType(MediaType.APPLICATION_JSON).content("{\"planCode\":\"PRO\"}"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("UNAUTHORIZED"));
    }

    @Test
    void order_suspendedMember_is403() throws Exception {
        changeStatus("UPDATE members SET status = 'SUSPENDED' WHERE id = ?");

        createOrder(member, "PRO")
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("MEMBER_SUSPENDED"));
    }

    @Test
    void order_whileSubscribed_is409() throws Exception {
        String[] order = orderFor(member);
        startWithNewCard(member, order[0], order[1]).andExpect(status().isOk());

        createOrder(member, "MAX")
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("ALREADY_SUBSCRIBED"))
                .andExpect(jsonPath("$.message").value("이미 유료 플랜을 이용 중입니다."));
    }

    // ── SUB-4 POST /api/subscriptions ────────────────

    @Test
    void start_newCard_returnsMySubscription_andHidesKeys(CapturedOutput output) throws Exception {
        String[] order = orderFor(member);

        String body = startWithNewCard(member, order[0], order[1])
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.planCode").value("PRO"))
                .andExpect(jsonPath("$.status").value("ACTIVE"))
                .andExpect(jsonPath("$.autoRenew").value(true))
                .andExpect(jsonPath("$.startedAt").value(endsWith("T00:00:00+09:00")))
                .andExpect(jsonPath("$.expiresAt").value(endsWith("T00:00:00+09:00")))
                .andExpect(jsonPath("$.nextBillingAt").value(endsWith("T00:00:00+09:00")))
                .andExpect(jsonPath("$.card.cardId").isNumber())
                .andExpect(jsonPath("$.card.company").value(FakePaymentGateway.CARD_COMPANY))
                .andExpect(jsonPath("$.card.maskedNumber").value(FakePaymentGateway.CARD_MASKED_NUMBER))
                .andReturn().getResponse().getContentAsString();

        // 빌링키·authKey는 응답에도 로그에도 없다
        String billingKey = billingKeyRepository.findAllByMemberIdOrderByIdDesc(member.getId()).get(0).getBillingKey();
        assertThat(body).doesNotContain(billingKey).doesNotContain(authKey).doesNotContain("billingKey");
        assertThat(output.getAll()).doesNotContain(billingKey).doesNotContain(authKey);

        // 내 구독 조회도 같은 결과
        mockMvc.perform(get("/subscriptions/me").header(HttpHeaders.AUTHORIZATION, "Bearer " + token(member)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.planCode").value("PRO"));
    }

    @Test
    void start_savedCard_returnsThatCard() throws Exception {
        String[] order = orderFor(member);
        IssuedCard issued = fakeGateway.issueBillingKey(order[1], "earlier-auth-key");
        BillingKey card = billingKeyRepository.saveAndFlush(new BillingKey(member.getId(), issued.billingKey(),
                issued.cardCompany(), issued.cardMaskedNumber()));

        startWithSavedCard(member, order[0], card.getId())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.planCode").value("PRO"))
                .andExpect(jsonPath("$.card.cardId").value(card.getId()));
    }

    @Test
    void start_withoutOrderId_is400() throws Exception {
        postJson("/subscriptions", member, "{\"cardId\":1}")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.message").value("주문 정보가 없습니다."));
    }

    @Test
    void start_bothCards_is400() throws Exception {
        String[] order = orderFor(member);

        postJson("/subscriptions", member, "{\"orderId\":\"" + order[0] + "\",\"customerKey\":\"" + order[1]
                + "\",\"authKey\":\"" + authKey + "\",\"cardId\":1}")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("새 카드(authKey)와 저장된 카드(cardId) 중 하나만 보내 주세요."));
    }

    @Test
    void start_declined_is402() throws Exception {
        String[] order = orderFor(member);
        fakeGateway.nextCall(NextCall.DECLINE);   // 카드 등록 거절

        startWithNewCard(member, order[0], order[1])
                .andExpect(status().isPaymentRequired())
                .andExpect(jsonPath("$.code").value("PAYMENT_FAILED"))
                .andExpect(jsonPath("$.message").value("결제가 승인되지 않았어요. 다른 카드로 다시 시도해 주세요."));
    }

    @Test
    void start_gatewayUnavailable_is502() throws Exception {
        String[] order = orderFor(member);
        fakeGateway.nextCall(NextCall.UNAVAILABLE);

        startWithNewCard(member, order[0], order[1])
                .andExpect(status().isBadGateway())
                .andExpect(jsonPath("$.code").value("PG_UNAVAILABLE"));
    }

    @Test
    void start_otherMembersOrder_is404() throws Exception {
        String[] othersOrder = orderFor(newMember());
        String[] myOrder = orderFor(member);

        startWithNewCard(member, othersOrder[0], myOrder[1])
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("ORDER_NOT_FOUND"))
                .andExpect(jsonPath("$.message").value("주문을 찾을 수 없습니다."));
    }

    @Test
    void start_otherMembersCard_is404() throws Exception {
        Member other = newMember();
        String[] othersOrder = orderFor(other);
        IssuedCard issued = fakeGateway.issueBillingKey(othersOrder[1], "others-auth-key");
        BillingKey othersCard = billingKeyRepository.saveAndFlush(new BillingKey(other.getId(), issued.billingKey(),
                issued.cardCompany(), issued.cardMaskedNumber()));
        String[] myOrder = orderFor(member);

        startWithSavedCard(member, myOrder[0], othersCard.getId())
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("CARD_NOT_FOUND"))
                .andExpect(jsonPath("$.message").value("카드를 찾을 수 없습니다."));
    }

    @Test
    void start_withoutToken_is401() throws Exception {
        mockMvc.perform(post("/subscriptions").contentType(MediaType.APPLICATION_JSON).content("{\"orderId\":\"x\"}"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void start_suspendedMember_is403() throws Exception {
        String[] order = orderFor(member);
        changeStatus("UPDATE members SET status = 'SUSPENDED' WHERE id = ?");

        startWithNewCard(member, order[0], order[1])
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("MEMBER_SUSPENDED"));
    }
}
