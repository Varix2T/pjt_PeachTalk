package com.peachfive.peachtalk.voice;

import static org.assertj.core.api.Assertions.assertThat;

import com.peachfive.peachtalk.character.entity.Character;
import com.peachfive.peachtalk.character.repository.CharacterRepository;
import com.peachfive.peachtalk.chat.entity.Conversation;
import com.peachfive.peachtalk.chat.entity.Message;
import com.peachfive.peachtalk.chat.entity.MessageEmotion;
import com.peachfive.peachtalk.chat.entity.MessageRole;
import com.peachfive.peachtalk.chat.repository.ConversationRepository;
import com.peachfive.peachtalk.chat.repository.MessageRepository;
import com.peachfive.peachtalk.common.config.ClockConfig;
import com.peachfive.peachtalk.common.exception.BusinessException;
import com.peachfive.peachtalk.common.exception.ErrorCode;
import com.peachfive.peachtalk.common.storage.FakeImageStorage;
import com.peachfive.peachtalk.subscription.entity.Payment;
import com.peachfive.peachtalk.subscription.entity.Subscription;
import com.peachfive.peachtalk.subscription.repository.PaymentRepository;
import com.peachfive.peachtalk.subscription.repository.SubscriptionRepository;
import com.peachfive.peachtalk.user.entity.Member;
import com.peachfive.peachtalk.user.repository.MemberRepository;
import com.peachfive.peachtalk.voice.dto.VoiceStateResponse;
import com.peachfive.peachtalk.voice.repository.MessageVoiceRepository;
import com.peachfive.peachtalk.voice.service.FakeAiTtsClient;
import com.peachfive.peachtalk.voice.service.VoiceService;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;

// 음성 요청(VOICE-1)과 백그라운드 합성 (S15P31C109-315). 가짜 합성(AI_TTS_CLIENT=fake 기본값)을 쓴다
// - 처음 요청: 1회 차감 → generating → 합성되면 ready. 다시 요청하면 합성·차감 없이 ready
// - 합성 실패: failed + 환불. 다시 요청하면 다시 차감하고 재시도
// - 멈춘 합성(기준 3분 초과)은 이어받되 차감은 한 번만. 늦게 끝난 옛 합성 결과는 반영하지 않는다
// - 동시에 여러 번 요청해도 합성·차감은 한 번
// 합성이 다른 스레드에서 자기 트랜잭션으로 커밋되므로 @Transactional(롤백)을 쓰지 않고 끝나면 직접 지운다
@SpringBootTest
class VoiceRequestTest {

    private static final int PRO_TTS_LIMIT = 80;

    @Autowired private VoiceService voiceService;
    @Autowired private MessageVoiceRepository messageVoiceRepository;
    @Autowired private FakeAiTtsClient fakeAiTtsClient;
    @Autowired private FakeImageStorage fakeImageStorage;
    @Autowired private MemberRepository memberRepository;
    @Autowired private CharacterRepository characterRepository;
    @Autowired private ConversationRepository conversationRepository;
    @Autowired private MessageRepository messageRepository;
    @Autowired private PaymentRepository paymentRepository;
    @Autowired private SubscriptionRepository subscriptionRepository;
    @Autowired private JdbcTemplate jdbcTemplate;

    private Long memberId;
    private Long characterId;
    private Long conversationId;

    @BeforeEach
    void setUp() {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        memberId = memberRepository.saveAndFlush(new Member("voicereq-" + suffix + "@example.com", "hashed",
                "r" + suffix, LocalDate.of(2001, 3, 14), null)).getId();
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

    private Message answer(String text) {
        return messageRepository.saveAndFlush(
                new Message(conversationId, MessageRole.ASSISTANT, text, MessageEmotion.HAPPY));
    }

    private VoiceStateResponse request(Message message) {
        return voiceService.requestVoice(memberId, characterId, message.getId());
    }

    // 음성 행의 상태 (없으면 null)
    private String status(Message message) {
        List<String> rows = jdbcTemplate.queryForList(
                "SELECT status FROM message_voices WHERE message_id = ?", String.class, message.getId());
        return rows.isEmpty() ? null : rows.getFirst();
    }

    // 백그라운드 합성이 끝날 때까지(GENERATING이 아닐 때까지) 최대 5초 기다린다
    private String awaitFinished(Message message) throws InterruptedException {
        for (int i = 0; i < 100; i++) {
            String status = status(message);
            if (!"GENERATING".equals(status)) {
                return status;
            }
            Thread.sleep(50);
        }
        return status(message);
    }

    private int usedToday() {
        Integer used = jdbcTemplate.queryForObject("SELECT COALESCE(SUM(used_count), 0) FROM daily_usages "
                + "WHERE member_id = ? AND usage_type = 'TTS'", Integer.class, memberId);
        return used == null ? 0 : used;
    }

    private void setUsedToday(int used) {
        jdbcTemplate.update("INSERT INTO daily_usages (member_id, usage_date, usage_type, used_count) VALUES (?, ?, 'TTS', ?) "
                        + "ON CONFLICT (member_id, usage_date, usage_type) DO UPDATE SET used_count = EXCLUDED.used_count",
                memberId, LocalDate.now(ClockConfig.KST), used);
    }

    private String chargeStatus(Message message) {
        List<String> rows = jdbcTemplate.queryForList(
                "SELECT status FROM usage_charges WHERE member_id = ? AND usage_type = 'TTS' AND request_key = ?",
                String.class, memberId, "tts:" + message.getId());
        return rows.isEmpty() ? null : rows.getFirst();
    }

    private ErrorCode errorOf(Runnable call) {
        try {
            call.run();
            return null;
        } catch (BusinessException e) {
            return e.getErrorCode();
        }
    }

    // ── 처음 요청 → 합성 → 재사용 ─────────────────────────────

    @Test
    void firstRequest_charges_generates_thenReady() throws InterruptedException {
        Message message = answer("오늘 많이 힘들었겠다.");

        VoiceStateResponse response = request(message);

        assertThat(response.voiceState()).isEqualTo("generating");
        assertThat(response.retryAfterMs()).isEqualTo(1500L);
        assertThat(awaitFinished(message)).isEqualTo("READY");
        String key = "chat-audio/" + characterId + "/" + message.getId() + ".wav";
        assertThat(messageVoiceRepository.findById(message.getId()).orElseThrow().getStorageKey()).isEqualTo(key);
        assertThat(fakeImageStorage.contains(key)).isTrue();
        assertThat(usedToday()).isEqualTo(1);
        assertThat(fakeAiTtsClient.callCount(message.getId())).isEqualTo(1);
    }

    // 이미 만든 음성은 합성·차감 없이 ready. 오늘 한도를 다 썼어도 받을 수 있다
    @Test
    void readyVoice_isReused_withoutChargeOrSynthesis_evenAtLimit() throws InterruptedException {
        Message message = answer("반가워");
        request(message);
        awaitFinished(message);
        setUsedToday(PRO_TTS_LIMIT);

        VoiceStateResponse again = request(message);

        assertThat(again.voiceState()).isEqualTo("ready");
        assertThat(again.retryAfterMs()).isNull();
        assertThat(usedToday()).isEqualTo(PRO_TTS_LIMIT);
        assertThat(fakeAiTtsClient.callCount(message.getId())).isEqualTo(1);
    }

    // 합성 중(기준 시간 안)이면 새로 합성·차감하지 않고 generating만
    @Test
    void inProgress_returnsGenerating_withoutChargeOrSynthesis() {
        Message message = answer("반가워");
        jdbcTemplate.update("INSERT INTO message_voices (message_id, status, voice_id, requested_at) "
                + "VALUES (?, 'GENERATING', 'niah_voice', ?)", message.getId(), OffsetDateTime.now().minusSeconds(5));

        VoiceStateResponse response = request(message);

        assertThat(response.voiceState()).isEqualTo("generating");
        assertThat(chargeStatus(message)).isNull();
        assertThat(fakeAiTtsClient.callCount(message.getId())).isZero();
    }

    // ── 실패 → 환불 → 재시도 ─────────────────────────────

    @Test
    void synthesisFailure_marksFailed_andRefunds_thenRetryChargesAgain() throws InterruptedException {
        Message message = answer("[음성실패] 반가워");

        request(message);

        assertThat(awaitFinished(message)).isEqualTo("FAILED");
        assertThat(usedToday()).isZero();
        assertThat(chargeStatus(message)).isEqualTo("REFUNDED");

        // 다시 요청하면 다시 차감하고 재시도한다 (또 실패 → 또 환불)
        VoiceStateResponse retry = request(message);

        assertThat(retry.voiceState()).isEqualTo("generating");
        assertThat(awaitFinished(message)).isEqualTo("FAILED");
        assertThat(usedToday()).isZero();
        assertThat(fakeAiTtsClient.callCount(message.getId())).isEqualTo(2);
    }

    // ── 한도 초과 ─────────────────────────────

    @Test
    void limitExceeded_is429_andLeavesNothing() {
        Message message = answer("반가워");
        setUsedToday(PRO_TTS_LIMIT);

        assertThat(errorOf(() -> request(message))).isEqualTo(ErrorCode.USAGE_LIMIT_EXCEEDED);
        assertThat(status(message)).isNull();
        assertThat(chargeStatus(message)).isNull();
        assertThat(fakeAiTtsClient.callCount(message.getId())).isZero();
    }

    // ── 멈춘 합성 이어받기 ─────────────────────────────

    // 기준 시간(3분)을 넘긴 합성 중은 이어받아 다시 합성한다. 그 합성의 차감이 남아 있으므로 다시 세지 않는다
    @Test
    void staleGenerating_isRestarted_withoutSecondCharge() throws InterruptedException {
        Message message = answer("반가워");
        jdbcTemplate.update("INSERT INTO message_voices (message_id, status, voice_id, requested_at) "
                + "VALUES (?, 'GENERATING', 'niah_voice', ?)", message.getId(), OffsetDateTime.now().minusMinutes(4));
        jdbcTemplate.update("INSERT INTO usage_charges (member_id, usage_type, request_key, usage_date, status, created_at, updated_at) "
                        + "VALUES (?, 'TTS', ?, ?, 'CHARGED', now(), now())",
                memberId, "tts:" + message.getId(), LocalDate.now(ClockConfig.KST));
        setUsedToday(1);

        VoiceStateResponse response = request(message);

        assertThat(response.voiceState()).isEqualTo("generating");
        assertThat(awaitFinished(message)).isEqualTo("READY");
        assertThat(usedToday()).isEqualTo(1);
    }

    // 이어받은 뒤 옛 합성이 늦게 끝나도 새 요청의 상태를 바꾸지 않는다 (requestedAt이 다름)
    @Test
    void lateResultOfOldRequest_isIgnored() {
        Message message = answer("반가워");
        OffsetDateTime current = OffsetDateTime.now().truncatedTo(ChronoUnit.MICROS);
        OffsetDateTime old = current.minusMinutes(4);
        messageVoiceRepository.insertGeneratingIfAbsent(message.getId(), "niah_voice", current);

        assertThat(messageVoiceRepository.markReady(message.getId(), old, "chat-audio/1/1.wav")).isZero();
        assertThat(messageVoiceRepository.markFailed(message.getId(), old)).isZero();
        assertThat(status(message)).isEqualTo("GENERATING");
        assertThat(messageVoiceRepository.markReady(message.getId(), current, "chat-audio/1/1.wav")).isEqualTo(1);
        assertThat(status(message)).isEqualTo("READY");
    }

    // ── 동시 요청 ─────────────────────────────

    // 같은 답변에 동시에 10번 요청해도 합성 1회·차감 1회
    @Test
    void concurrentRequests_synthesizeOnce_andChargeOnce() throws Exception {
        Message message = answer("반가워");
        int threads = 10;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch start = new CountDownLatch(1);
        try {
            List<CompletableFuture<Object>> results = IntStream.range(0, threads)
                    .mapToObj(i -> CompletableFuture.supplyAsync(() -> {
                        try {
                            start.await();
                            return (Object) request(message).voiceState();
                        } catch (BusinessException e) {
                            return e.getErrorCode();
                        } catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                            return e;
                        }
                    }, pool))
                    .toList();
            start.countDown();
            List<Object> states = results.stream().map(CompletableFuture::join).toList();

            assertThat(states).allMatch(state -> state.equals("generating") || state.equals("ready"));
        } finally {
            pool.shutdown();
            pool.awaitTermination(5, TimeUnit.SECONDS);
        }

        assertThat(awaitFinished(message)).isEqualTo("READY");
        assertThat(fakeAiTtsClient.callCount(message.getId())).isEqualTo(1);
        assertThat(usedToday()).isEqualTo(1);
        Map<String, Object> charges = jdbcTemplate.queryForMap(
                "SELECT COUNT(*) AS n FROM usage_charges WHERE member_id = ? AND usage_type = 'TTS'", memberId);
        assertThat(((Number) charges.get("n")).intValue()).isEqualTo(1);
    }
}
