package com.peachfive.peachtalk.voice;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.peachfive.peachtalk.character.entity.Character;
import com.peachfive.peachtalk.character.repository.CharacterRepository;
import com.peachfive.peachtalk.chat.entity.Conversation;
import com.peachfive.peachtalk.chat.entity.Message;
import com.peachfive.peachtalk.chat.entity.MessageEmotion;
import com.peachfive.peachtalk.chat.entity.MessageRole;
import com.peachfive.peachtalk.chat.repository.ConversationRepository;
import com.peachfive.peachtalk.chat.repository.MessageRepository;
import com.peachfive.peachtalk.common.config.ClockConfig;
import com.peachfive.peachtalk.common.security.JwtProvider;
import com.peachfive.peachtalk.subscription.entity.Payment;
import com.peachfive.peachtalk.subscription.entity.Subscription;
import com.peachfive.peachtalk.subscription.repository.PaymentRepository;
import com.peachfive.peachtalk.subscription.repository.SubscriptionRepository;
import com.peachfive.peachtalk.user.entity.Member;
import com.peachfive.peachtalk.user.repository.MemberRepository;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpHeaders;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

// 음성 API 세 개 (VOICE-1~3, S15P31C109-315). 가짜 합성(AI_TTS_CLIENT=fake)·가짜 저장소로 앱 요청부터 WAV 전달까지 확인한다
// 확인 규칙의 경우별 결과는 VoiceStateTest, 차감·동시 요청은 VoiceRequestTest에서 자세히 본다. 여기서는 HTTP 상태·본문·헤더를 본다
// 합성이 다른 스레드에서 커밋되므로 @Transactional(롤백)을 쓰지 않고 끝나면 직접 지운다
@SpringBootTest
@AutoConfigureMockMvc
class VoiceApiTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private JwtProvider jwtProvider;
    @Autowired private MemberRepository memberRepository;
    @Autowired private CharacterRepository characterRepository;
    @Autowired private ConversationRepository conversationRepository;
    @Autowired private MessageRepository messageRepository;
    @Autowired private PaymentRepository paymentRepository;
    @Autowired private SubscriptionRepository subscriptionRepository;
    @Autowired private JdbcTemplate jdbcTemplate;

    private final List<Long> memberIds = new ArrayList<>();
    private Member proMember;
    private Long characterId;
    private Long conversationId;

    @BeforeEach
    void setUp() {
        characterId = characterRepository.findAll().stream()
                .filter(c -> c.getVoiceId() != null)
                .map(Character::getId)
                .findFirst()
                .orElseThrow();
        proMember = createMember();
        subscribe(proMember.getId(), "PRO");
        conversationId = conversationRepository.saveAndFlush(new Conversation(proMember.getId(), characterId)).getId();
    }

    // 외래 키 순서대로 지운다 (음성 → 메시지 → 대화방, 사용량 → 구독 → 결제 → 회원)
    @AfterEach
    void cleanUp() {
        for (Long memberId : memberIds) {
            jdbcTemplate.update("DELETE FROM message_voices WHERE message_id IN (SELECT m.id FROM messages m "
                    + "JOIN conversations c ON c.id = m.conversation_id WHERE c.member_id = ?)", memberId);
            jdbcTemplate.update("DELETE FROM messages WHERE conversation_id IN "
                    + "(SELECT id FROM conversations WHERE member_id = ?)", memberId);
            jdbcTemplate.update("DELETE FROM conversations WHERE member_id = ?", memberId);
            jdbcTemplate.update("DELETE FROM usage_charges WHERE member_id = ?", memberId);
            jdbcTemplate.update("DELETE FROM daily_usages WHERE member_id = ?", memberId);
            jdbcTemplate.update("DELETE FROM subscriptions WHERE member_id = ?", memberId);
            jdbcTemplate.update("DELETE FROM payments WHERE member_id = ?", memberId);
            jdbcTemplate.update("DELETE FROM members WHERE id = ?", memberId);
        }
    }

    // ── 도우미 ─────────────────────────────

    private Member createMember() {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        Member member = memberRepository.saveAndFlush(new Member("voiceapi-" + suffix + "@example.com", "hashed",
                "a" + suffix, LocalDate.of(2001, 3, 14), null));
        memberIds.add(member.getId());
        return member;
    }

    private void subscribe(Long memberId, String planCode) {
        OffsetDateTime now = OffsetDateTime.now();
        Payment payment = paymentRepository.saveAndFlush(
                new Payment(memberId, "order-" + UUID.randomUUID(), "TOSS", planCode, 4900));
        subscriptionRepository.saveAndFlush(
                Subscription.paid(memberId, planCode, payment.getId(), now.minusDays(1), now.plusDays(29)));
    }

    private Message answer(Long conversationId) {
        return messageRepository.saveAndFlush(
                new Message(conversationId, MessageRole.ASSISTANT, "오늘 많이 힘들었겠다.", MessageEmotion.WORRIED));
    }

    private MockHttpServletRequestBuilder as(Member member, MockHttpServletRequestBuilder request) {
        return request.header(HttpHeaders.AUTHORIZATION,
                "Bearer " + jwtProvider.createAccessToken(member.getId(), member.getRole().name()));
    }

    private static String voiceUrl(Long characterId, Message message) {
        return "/chats/" + characterId + "/messages/" + message.getId() + "/voice";
    }

    // 백그라운드 합성이 끝날 때까지 최대 5초 기다린다
    private void awaitFinished(Message message) throws InterruptedException {
        for (int i = 0; i < 100; i++) {
            List<String> rows = jdbcTemplate.queryForList(
                    "SELECT status FROM message_voices WHERE message_id = ?", String.class, message.getId());
            if (!rows.isEmpty() && !"GENERATING".equals(rows.getFirst())) {
                return;
            }
            Thread.sleep(50);
        }
    }

    // ── 정상 흐름 ─────────────────────────────

    // 요청(202) → 상태 확인(ready) → WAV 받기 → 다시 요청하면 200 ready
    @Test
    void requestThenPollThenDownload() throws Exception {
        Message message = answer(conversationId);
        String url = voiceUrl(characterId, message);

        mockMvc.perform(as(proMember, post(url)))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.messageId").value(String.valueOf(message.getId())))
                .andExpect(jsonPath("$.voiceState").value("generating"))
                .andExpect(jsonPath("$.retryAfterMs").value(1500));
        awaitFinished(message);

        mockMvc.perform(as(proMember, get(url)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.voiceState").value("ready"))
                .andExpect(jsonPath("$.retryAfterMs").doesNotExist());

        byte[] wav = mockMvc.perform(as(proMember, get(url + "/audio")))
                .andExpect(status().isOk())
                .andExpect(content().contentType("audio/wav"))
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "private, max-age=86400"))
                .andReturn().getResponse().getContentAsByteArray();
        assertThat(new String(Arrays.copyOfRange(wav, 0, 4), StandardCharsets.US_ASCII)).isEqualTo("RIFF");

        mockMvc.perform(as(proMember, post(url)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.voiceState").value("ready"));
    }

    // 숨긴 캐릭터 (S15P31C109-404): 새 합성은 409 CHARACTER_HIDDEN이고 한도도 줄지 않는다
    // 이미 만든 음성은 그대로 다시 들을 수 있다 (읽기 전용)
    // 이 테스트 클래스는 트랜잭션 롤백이 없어 시드 캐릭터의 숨김을 finally에서 되돌린다
    @Test
    void hiddenCharacter_blocksNewSynthesis_butReadyVoiceIsReplayable() throws Exception {
        Message ready = answer(conversationId);
        mockMvc.perform(as(proMember, post(voiceUrl(characterId, ready)))).andExpect(status().isAccepted());
        awaitFinished(ready);
        Message fresh = answer(conversationId);

        jdbcTemplate.update("UPDATE characters SET hidden_at = now() WHERE id = ?", characterId);
        try {
            mockMvc.perform(as(proMember, post(voiceUrl(characterId, fresh))))
                    .andExpect(status().isConflict())
                    .andExpect(jsonPath("$.code").value("CHARACTER_HIDDEN"));
            assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM usage_charges WHERE member_id = ?",
                    Integer.class, proMember.getId())).isEqualTo(1);   // 앞서 만든 음성 1건만

            mockMvc.perform(as(proMember, post(voiceUrl(characterId, ready))))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.voiceState").value("ready"));
            mockMvc.perform(as(proMember, get(voiceUrl(characterId, ready) + "/audio")))
                    .andExpect(status().isOk());
        } finally {
            jdbcTemplate.update("UPDATE characters SET hidden_at = NULL WHERE id = ?", characterId);
        }
    }

    // 요청한 적 없으면 상태는 none, 파일은 409
    @Test
    void beforeRequest_stateIsNone_andAudioIs409() throws Exception {
        Message message = answer(conversationId);
        String url = voiceUrl(characterId, message);

        mockMvc.perform(as(proMember, get(url)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.voiceState").value("none"));
        mockMvc.perform(as(proMember, get(url + "/audio")))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("VOICE_NOT_READY"));
    }

    // ── 오류 ─────────────────────────────

    @Test
    void withoutToken_is401() throws Exception {
        Message message = answer(conversationId);

        mockMvc.perform(post(voiceUrl(characterId, message)))
                .andExpect(status().isUnauthorized());
    }

    // 남의 메시지는 세 API 모두 404 (있는지 알리지 않는다)
    @Test
    void otherMembersMessage_is404_onAllApis() throws Exception {
        Message message = answer(conversationId);
        Member other = createMember();
        subscribe(other.getId(), "PRO");
        String url = voiceUrl(characterId, message);

        mockMvc.perform(as(other, post(url))).andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("NOT_FOUND"));
        mockMvc.perform(as(other, get(url))).andExpect(status().isNotFound());
        mockMvc.perform(as(other, get(url + "/audio"))).andExpect(status().isNotFound());
    }

    @Test
    void freeMember_is403() throws Exception {
        Member free = createMember();
        Long freeConversationId = conversationRepository.saveAndFlush(new Conversation(free.getId(), characterId)).getId();
        Message message = answer(freeConversationId);

        mockMvc.perform(as(free, post(voiceUrl(characterId, message))))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("VOICE_PLAN_REQUIRED"));
    }

    @Test
    void dailyLimitReached_is429() throws Exception {
        Message message = answer(conversationId);
        jdbcTemplate.update("INSERT INTO daily_usages (member_id, usage_date, usage_type, used_count) VALUES (?, ?, 'TTS', 80)",
                proMember.getId(), LocalDate.now(ClockConfig.KST));

        mockMvc.perform(as(proMember, post(voiceUrl(characterId, message))))
                .andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.code").value("USAGE_LIMIT_EXCEEDED"));
    }
}
