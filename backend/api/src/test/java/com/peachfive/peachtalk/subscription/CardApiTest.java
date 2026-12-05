package com.peachfive.peachtalk.subscription;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.peachfive.peachtalk.common.security.JwtProvider;
import com.peachfive.peachtalk.subscription.dto.IssuedCard;
import com.peachfive.peachtalk.subscription.entity.AutoRenewal;
import com.peachfive.peachtalk.subscription.entity.BillingKey;
import com.peachfive.peachtalk.subscription.entity.PaymentCustomer;
import com.peachfive.peachtalk.subscription.repository.AutoRenewalRepository;
import com.peachfive.peachtalk.subscription.repository.BillingKeyRepository;
import com.peachfive.peachtalk.subscription.repository.PaymentCustomerRepository;
import com.peachfive.peachtalk.subscription.service.FakePaymentGateway;
import com.peachfive.peachtalk.subscription.service.FakePaymentGateway.NextCall;
import com.peachfive.peachtalk.user.entity.Member;
import com.peachfive.peachtalk.user.repository.MemberRepository;
import jakarta.persistence.EntityManager;
import java.time.LocalDate;
import java.time.OffsetDateTime;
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

// 카드 목록(CARD-1)·삭제(CARD-2)를 실제 주소로 호출해 응답 모양·상태 코드를 확인한다
// 결제는 가짜 연결부. Access Token은 JwtProvider로 직접 만든다
// @Transactional: 테스트마다 끝나면 DB는 롤백된다
@SpringBootTest
@AutoConfigureMockMvc
@Transactional
class CardApiTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private JwtProvider jwtProvider;
    @Autowired private FakePaymentGateway fakeGateway;
    @Autowired private MemberRepository memberRepository;
    @Autowired private PaymentCustomerRepository paymentCustomerRepository;
    @Autowired private BillingKeyRepository billingKeyRepository;
    @Autowired private AutoRenewalRepository autoRenewalRepository;
    @Autowired private JdbcTemplate jdbcTemplate;
    @Autowired private EntityManager entityManager;

    private Member member;

    @BeforeEach
    void setUp() {
        fakeGateway.reset();
        member = newMember();
    }

    private Member newMember() {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        Member saved = memberRepository.saveAndFlush(new Member("cardapi-" + suffix + "@example.com", "hashed",
                "c" + suffix, LocalDate.of(2001, 3, 14), null));
        paymentCustomerRepository.saveAndFlush(PaymentCustomer.issue(saved.getId()));
        return saved;
    }

    private BillingKey card(Member owner) {
        String customerKey = paymentCustomerRepository.findById(owner.getId()).orElseThrow().getCustomerKey();
        IssuedCard issued = fakeGateway.issueBillingKey(customerKey, "auth-" + UUID.randomUUID());
        return billingKeyRepository.saveAndFlush(new BillingKey(owner.getId(), issued.billingKey(),
                issued.cardCompany(), issued.cardMaskedNumber()));
    }

    private void useForContract(BillingKey card) {
        OffsetDateTime now = OffsetDateTime.now();
        autoRenewalRepository.saveAndFlush(AutoRenewal.start(member.getId(), "PRO", card.getId(), now, now.plusMonths(1)));
    }

    private String token() {
        return jwtProvider.createAccessToken(member.getId(), member.getRole().name());
    }

    private ResultActions getCards() throws Exception {
        return mockMvc.perform(get("/cards").header(HttpHeaders.AUTHORIZATION, "Bearer " + token()));
    }

    private ResultActions deleteCard(Object cardId) throws Exception {
        return mockMvc.perform(delete("/cards/" + cardId).header(HttpHeaders.AUTHORIZATION, "Bearer " + token()));
    }

    private void suspend() {
        jdbcTemplate.update("UPDATE members SET status = 'SUSPENDED' WHERE id = ?", member.getId());
        entityManager.clear();
    }

    // ── CARD-1 GET /api/cards ─────────────────────

    @Test
    void list_returnsCards_withInUse_andNoBillingKey() throws Exception {
        BillingKey inUse = card(member);
        BillingKey spare = card(member);
        useForContract(inUse);

        String body = getCards()
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.cards.length()").value(2))
                .andExpect(jsonPath("$.cards[0].cardId").value(spare.getId()))
                .andExpect(jsonPath("$.cards[0].company").value(FakePaymentGateway.CARD_COMPANY))
                .andExpect(jsonPath("$.cards[0].maskedNumber").value(FakePaymentGateway.CARD_MASKED_NUMBER))
                .andExpect(jsonPath("$.cards[0].inUse").value(false))
                .andExpect(jsonPath("$.cards[1].cardId").value(inUse.getId()))
                .andExpect(jsonPath("$.cards[1].inUse").value(true))
                .andReturn().getResponse().getContentAsString();

        assertThat(body).doesNotContain(inUse.getBillingKey()).doesNotContain(spare.getBillingKey())
                .doesNotContain("billingKey");
    }

    @Test
    void list_noCards_isEmptyArray() throws Exception {
        getCards()
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.cards").isArray())
                .andExpect(jsonPath("$.cards.length()").value(0));
    }

    @Test
    void list_withoutToken_is401() throws Exception {
        mockMvc.perform(get("/cards"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("UNAUTHORIZED"));
    }

    @Test
    void list_suspendedMember_is403() throws Exception {
        suspend();

        getCards()
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("MEMBER_SUSPENDED"));
    }

    // ── CARD-2 DELETE /api/cards/{cardId} ─────────

    @Test
    void delete_is204_andCardIsGoneFromList() throws Exception {
        BillingKey card = card(member);

        deleteCard(card.getId())
                .andExpect(status().isNoContent())
                .andExpect(content().string(""));

        getCards().andExpect(jsonPath("$.cards.length()").value(0));
    }

    @Test
    void delete_cardInUse_is409() throws Exception {
        BillingKey card = card(member);
        useForContract(card);

        deleteCard(card.getId())
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("CARD_IN_USE"))
                .andExpect(jsonPath("$.message").value("자동 결제에 사용 중인 카드는 삭제할 수 없습니다."));
    }

    @Test
    void delete_otherMembersCard_is404() throws Exception {
        BillingKey othersCard = card(newMember());

        deleteCard(othersCard.getId())
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("CARD_NOT_FOUND"))
                .andExpect(jsonPath("$.message").value("카드를 찾을 수 없습니다."));
    }

    @Test
    void delete_tossFails_is502() throws Exception {
        BillingKey card = card(member);
        fakeGateway.nextCall(NextCall.UNAVAILABLE);

        deleteCard(card.getId())
                .andExpect(status().isBadGateway())
                .andExpect(jsonPath("$.code").value("PG_UNAVAILABLE"));

        getCards().andExpect(jsonPath("$.cards.length()").value(1));
    }

    @Test
    void delete_nonNumericCardId_is400() throws Exception {
        deleteCard("abc")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
    }

    @Test
    void delete_withoutToken_is401() throws Exception {
        mockMvc.perform(delete("/cards/1"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void delete_suspendedMember_is403() throws Exception {
        BillingKey card = card(member);
        suspend();

        deleteCard(card.getId())
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("MEMBER_SUSPENDED"));
    }
}
