package com.peachfive.peachtalk.voice.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;

import com.peachfive.peachtalk.character.entity.Character;
import com.peachfive.peachtalk.character.repository.CharacterRepository;
import com.peachfive.peachtalk.chat.entity.Conversation;
import com.peachfive.peachtalk.chat.entity.Message;
import com.peachfive.peachtalk.chat.entity.MessageEmotion;
import com.peachfive.peachtalk.chat.entity.MessageRole;
import com.peachfive.peachtalk.chat.repository.ConversationRepository;
import com.peachfive.peachtalk.chat.repository.MessageRepository;
import com.peachfive.peachtalk.subscription.entity.Payment;
import com.peachfive.peachtalk.subscription.entity.Subscription;
import com.peachfive.peachtalk.subscription.entity.UsageType;
import com.peachfive.peachtalk.subscription.repository.PaymentRepository;
import com.peachfive.peachtalk.subscription.repository.SubscriptionRepository;
import com.peachfive.peachtalk.subscription.service.UsageService;
import com.peachfive.peachtalk.user.entity.Member;
import com.peachfive.peachtalk.user.repository.MemberRepository;
import com.peachfive.peachtalk.voice.dto.AiTtsRequest;
import com.peachfive.peachtalk.voice.repository.MessageVoiceRepository;
import com.peachfive.peachtalk.voice.service.VoiceSynthesisService.SynthesisJob;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;

// 합성 실패 처리: FAILED와 사용량 환불을 한 트랜잭션으로 커밋한다 (S15P31C109-334)
// 전에는 따로 커밋해서, FAILED가 보인 직후 환불 전이라 사용량이 남아 있는 틈이 있었다 (CI에서 VoiceRequestTest가 가끔 실패)
// fail()을 직접 불러 확인한다. 실패 처리가 자기 트랜잭션으로 커밋되므로 @Transactional(롤백)을 쓰지 않고 끝나면 직접 지운다
@SpringBootTest
class VoiceSynthesisFailureTest {

    @Autowired private VoiceSynthesisService voiceSynthesisService;
    @Autowired private AiTtsClient aiTtsClient;
    @Autowired private UsageService usageService;
    @Autowired private PlatformTransactionManager transactionManager;
    @Autowired private MemberRepository memberRepository;
    @Autowired private CharacterRepository characterRepository;
    @Autowired private ConversationRepository conversationRepository;
    @Autowired private MessageRepository messageRepository;
    @Autowired private MessageVoiceRepository messageVoiceRepository;
    @Autowired private PaymentRepository paymentRepository;
    @Autowired private SubscriptionRepository subscriptionRepository;
    @Autowired private JdbcTemplate jdbcTemplate;

    private Long memberId;
    private Long characterId;
    private Long conversationId;

    @BeforeEach
    void setUp() {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        memberId = memberRepository.saveAndFlush(new Member("voicefail-" + suffix + "@example.com", "hashed",
                "f" + suffix, LocalDate.of(2001, 3, 14), null)).getId();
        characterId = characterRepository.findAll().stream()
                .filter(c -> c.getVoiceId() != null)
                .map(Character::getId)
                .findFirst()
                .orElseThrow();
        conversationId = conversationRepository.saveAndFlush(new Conversation(memberId, characterId)).getId();
        OffsetDateTime now = OffsetDateTime.now();
        Payment payment = paymentRepository.saveAndFlush(
                new Payment(memberId, "order-" + UUID.randomUUID(), "TOSS", "PRO", 4900));
        subscriptionRepository.saveAndFlush(
                Subscription.paid(memberId, "PRO", payment.getId(), now.minusDays(1), now.plusDays(29)));
    }

    // 외래 키 순서대로 지운다 (음성 → 메시지 → 대화방, 사용량 → 구독 → 결제 → 회원)
    @AfterEach
    void cleanUp() {
        jdbcTemplate.update("DELETE FROM message_voices WHERE message_id IN "
                + "(SELECT id FROM messages WHERE conversation_id = ?)", conversationId);
        jdbcTemplate.update("DELETE FROM messages WHERE conversation_id = ?", conversationId);
        jdbcTemplate.update("DELETE FROM conversations WHERE id = ?", conversationId);
        jdbcTemplate.update("DELETE FROM usage_charges WHERE member_id = ?", memberId);
        jdbcTemplate.update("DELETE FROM daily_usages WHERE member_id = ?", memberId);
        jdbcTemplate.update("DELETE FROM subscriptions WHERE member_id = ?", memberId);
        jdbcTemplate.update("DELETE FROM payments WHERE member_id = ?", memberId);
        jdbcTemplate.update("DELETE FROM members WHERE id = ?", memberId);
    }

    // ── 도우미 ─────────────────────────────

    // 요청 직후 상태로 맞춘다: 1회 차감 + GENERATING (VoiceService.requestVoice와 같은 순서)
    private SynthesisJob generatingJob() {
        Message message = messageRepository.saveAndFlush(
                new Message(conversationId, MessageRole.ASSISTANT, "반가워", MessageEmotion.HAPPY));
        OffsetDateTime requestedAt = OffsetDateTime.now().truncatedTo(ChronoUnit.MICROS);
        usageService.charge(memberId, UsageType.TTS, VoiceSynthesisService.usageKey(message.getId()));
        messageVoiceRepository.insertGeneratingIfAbsent(message.getId(), "niah_voice", requestedAt);
        AiTtsRequest request = new AiTtsRequest(memberId, characterId, message.getId(), message.getText(), "happy", "niah_voice");
        return new SynthesisJob(memberId, request, requestedAt);
    }

    private String voiceStatus(SynthesisJob job) {
        return jdbcTemplate.queryForObject("SELECT status FROM message_voices WHERE message_id = ?",
                String.class, job.request().messageId());
    }

    private String chargeStatus(SynthesisJob job) {
        List<String> rows = jdbcTemplate.queryForList(
                "SELECT status FROM usage_charges WHERE member_id = ? AND usage_type = 'TTS' AND request_key = ?",
                String.class, memberId, VoiceSynthesisService.usageKey(job.request().messageId()));
        return rows.isEmpty() ? null : rows.getFirst();
    }

    private int usedToday() {
        Integer used = jdbcTemplate.queryForObject("SELECT COALESCE(SUM(used_count), 0) FROM daily_usages "
                + "WHERE member_id = ? AND usage_type = 'TTS'", Integer.class, memberId);
        return used == null ? 0 : used;
    }

    // ── 테스트 ─────────────────────────────

    // 실패 처리가 끝나면 FAILED와 환불이 함께 보인다
    @Test
    void fail_marksFailedAndRefundsTogether() {
        SynthesisJob job = generatingJob();
        assertThat(usedToday()).isEqualTo(1);

        voiceSynthesisService.fail(job);

        assertThat(voiceStatus(job)).isEqualTo("FAILED");
        assertThat(chargeStatus(job)).isEqualTo("REFUNDED");
        assertThat(usedToday()).isZero();
    }

    // 환불 중 오류가 나면 FAILED도 되돌아간다 (GENERATING·차감 그대로 → 기준 시간 뒤 failed로 보이고 다시 요청하면 이어받는다)
    @Test
    void refundError_rollsBackFailedToo() {
        SynthesisJob job = generatingJob();
        UsageService failingUsage = mock(UsageService.class);
        doThrow(new IllegalStateException("환불 실패")).when(failingUsage).refund(anyLong(), any(UsageType.class), anyString());
        VoiceSynthesisService service = new VoiceSynthesisService(
                aiTtsClient, messageVoiceRepository, failingUsage, transactionManager, 1, 1);
        try {
            service.fail(job);   // 예외를 밖으로 던지지 않고 로그만 남긴다
        } finally {
            service.shutdown();
        }

        assertThat(voiceStatus(job)).isEqualTo("GENERATING");
        assertThat(chargeStatus(job)).isEqualTo("CHARGED");
        assertThat(usedToday()).isEqualTo(1);
    }

    // 다른 요청이 이미 이어받은 합성(requestedAt이 다름)이면 FAILED로 바꾸지도, 환불하지도 않는다
    @Test
    void staleJob_changesNothing() {
        SynthesisJob job = generatingJob();
        SynthesisJob oldJob = new SynthesisJob(memberId, job.request(), job.requestedAt().minusMinutes(5));

        voiceSynthesisService.fail(oldJob);

        assertThat(voiceStatus(job)).isEqualTo("GENERATING");
        assertThat(chargeStatus(job)).isEqualTo("CHARGED");
        assertThat(usedToday()).isEqualTo(1);
    }
}
