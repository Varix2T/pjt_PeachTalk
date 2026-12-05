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
import com.peachfive.peachtalk.common.exception.BusinessException;
import com.peachfive.peachtalk.common.exception.ErrorCode;
import com.peachfive.peachtalk.subscription.entity.Payment;
import com.peachfive.peachtalk.subscription.entity.Subscription;
import com.peachfive.peachtalk.subscription.repository.PaymentRepository;
import com.peachfive.peachtalk.subscription.repository.SubscriptionRepository;
import com.peachfive.peachtalk.user.entity.Member;
import com.peachfive.peachtalk.user.repository.MemberRepository;
import com.peachfive.peachtalk.voice.dto.VoiceStateResponse;
import com.peachfive.peachtalk.voice.service.VoiceService;
import jakarta.persistence.EntityManager;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

// 답변 음성 확인 규칙과 상태 조회 (VOICE-2, S15P31C109-315)
// 확인 순서: ① 본인 대화방의 정상 AI 답변(404) → ② 음성 가능(400) → ③ 음성 플랜(403)
// 합성 중 기준 시간은 application.properties의 3분, 다시 물어볼 간격은 1500ms
// @Transactional: 테스트마다 끝나면 롤백된다 (캐릭터 voice_id를 바꾼 것도 되돌아간다)
@SpringBootTest
@Transactional
class VoiceStateTest {

    @Autowired private VoiceService voiceService;
    @Autowired private MemberRepository memberRepository;
    @Autowired private CharacterRepository characterRepository;
    @Autowired private ConversationRepository conversationRepository;
    @Autowired private MessageRepository messageRepository;
    @Autowired private PaymentRepository paymentRepository;
    @Autowired private SubscriptionRepository subscriptionRepository;
    @Autowired private JdbcTemplate jdbcTemplate;
    @Autowired private EntityManager entityManager;

    private Long memberId;
    private Long characterId;
    private Long conversationId;

    @BeforeEach
    void setUp() {
        memberId = createMember();
        characterId = voicedCharacter().getId();
        conversationId = conversationRepository.saveAndFlush(new Conversation(memberId, characterId)).getId();
        subscribe(memberId, "PRO");
    }

    // ── 도우미 ─────────────────────────────

    private Long createMember() {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        return memberRepository.saveAndFlush(new Member("voice-" + suffix + "@example.com", "hashed",
                "v" + suffix, LocalDate.of(2001, 3, 14), null)).getId();
    }

    // 시드 캐릭터 중 음성 ID가 있는 캐릭터 (V17: 세 캐릭터 모두 있음)
    private Character voicedCharacter() {
        return characterRepository.findAll().stream()
                .filter(c -> c.getVoiceId() != null)
                .findFirst()
                .orElseThrow();
    }

    // 지금 이용 중인 유료 플랜 (어제 시작, 한 달 뒤 끝)
    private void subscribe(Long memberId, String planCode) {
        OffsetDateTime now = OffsetDateTime.now();
        Payment payment = paymentRepository.saveAndFlush(
                new Payment(memberId, "order-" + UUID.randomUUID(), "TOSS", planCode, 4900));
        subscriptionRepository.saveAndFlush(
                Subscription.paid(memberId, planCode, payment.getId(), now.minusDays(1), now.plusDays(29)));
    }

    private Message answer(Long conversationId, String text) {
        return messageRepository.saveAndFlush(
                new Message(conversationId, MessageRole.ASSISTANT, text, MessageEmotion.HAPPY));
    }

    private Message answer() {
        return answer(conversationId, "오늘 많이 힘들었겠다.");
    }

    // DB를 직접 바꾼 뒤 JPA가 기억해 둔 옛 값을 비운다
    private void sql(String sql, Object... args) {
        entityManager.flush();
        jdbcTemplate.update(sql, args);
        entityManager.clear();
    }

    private void voiceRow(Message message, String status, String storageKey, OffsetDateTime requestedAt) {
        sql("INSERT INTO message_voices (message_id, status, voice_id, storage_key, requested_at) VALUES (?, ?, 'niah_voice', ?, ?)",
                message.getId(), status, storageKey, requestedAt);
    }

    private VoiceStateResponse state(Message message) {
        return voiceService.getVoice(memberId, characterId, message.getId());
    }

    private ErrorCode errorOf(Long memberId, Long characterId, Long messageId) {
        try {
            voiceService.getVoice(memberId, characterId, messageId);
            return null;
        } catch (BusinessException e) {
            return e.getErrorCode();
        }
    }

    // ── 상태 조회 ─────────────────────────────

    @Test
    void neverRequested_isNone() {
        Message message = answer();

        VoiceStateResponse response = state(message);

        assertThat(response.messageId()).isEqualTo(String.valueOf(message.getId()));
        assertThat(response.voiceState()).isEqualTo("none");
        assertThat(response.retryAfterMs()).isNull();
    }

    @Test
    void ready_isReady() {
        Message message = answer();
        voiceRow(message, "READY", "chat-audio/" + characterId + "/" + message.getId() + ".wav", OffsetDateTime.now());

        assertThat(state(message).voiceState()).isEqualTo("ready");
    }

    @Test
    void generating_isGenerating_withRetryAfter() {
        Message message = answer();
        voiceRow(message, "GENERATING", null, OffsetDateTime.now().minusSeconds(10));

        VoiceStateResponse response = state(message);

        assertThat(response.voiceState()).isEqualTo("generating");
        assertThat(response.retryAfterMs()).isEqualTo(1500L);
    }

    // 기준 시간(3분)보다 오래된 합성 중은 멈춘 것으로 보고 failed → 앱이 다시 요청할 수 있다
    @Test
    void generatingLongerThanTimeout_isFailed() {
        Message message = answer();
        voiceRow(message, "GENERATING", null, OffsetDateTime.now().minusMinutes(4));

        assertThat(state(message).voiceState()).isEqualTo("failed");
    }

    @Test
    void failed_isFailed() {
        Message message = answer();
        voiceRow(message, "FAILED", null, OffsetDateTime.now());

        assertThat(state(message).voiceState()).isEqualTo("failed");
    }

    // ── ① 404: 본인 대화방의 정상 AI 답변이 아님 ─────────────────────────────

    @Test
    void missingMessage_is404() {
        assertThat(errorOf(memberId, characterId, Long.MAX_VALUE)).isEqualTo(ErrorCode.NOT_FOUND);
    }

    @Test
    void otherMembersMessage_is404() {
        Long otherMemberId = createMember();
        Long otherConversationId = conversationRepository.saveAndFlush(
                new Conversation(otherMemberId, characterId)).getId();
        Message othersAnswer = answer(otherConversationId, "다른 회원의 답변");

        assertThat(errorOf(memberId, characterId, othersAnswer.getId())).isEqualTo(ErrorCode.NOT_FOUND);
    }

    @Test
    void userMessage_is404() {
        Message userMessage = messageRepository.saveAndFlush(new Message(conversationId, MessageRole.USER, "안녕"));

        assertThat(errorOf(memberId, characterId, userMessage.getId())).isEqualTo(ErrorCode.NOT_FOUND);
    }

    @Test
    void blockedMessage_is404() {
        Message message = answer();
        message.block();
        messageRepository.saveAndFlush(message);

        assertThat(errorOf(memberId, characterId, message.getId())).isEqualTo(ErrorCode.NOT_FOUND);
    }

    // 주소의 캐릭터가 메시지의 대화방 캐릭터와 다르면 404
    @Test
    void otherCharacterInPath_is404() {
        Message message = answer();
        Long otherCharacterId = characterRepository.findAll().stream()
                .map(Character::getId)
                .filter(id -> !id.equals(characterId))
                .findFirst()
                .orElseThrow();
        conversationRepository.saveAndFlush(new Conversation(memberId, otherCharacterId));

        assertThat(errorOf(memberId, otherCharacterId, message.getId())).isEqualTo(ErrorCode.NOT_FOUND);
    }

    // ── ② 400: 음성으로 만들 수 없음 ─────────────────────────────

    @Test
    void characterWithoutVoiceId_is400() {
        Message message = answer();
        sql("UPDATE characters SET voice_id = NULL WHERE id = ?", characterId);

        assertThat(errorOf(memberId, characterId, message.getId())).isEqualTo(ErrorCode.VOICE_NOT_SUPPORTED);
    }

    // FastAPI /tts는 앞뒤 공백을 지운 뒤 1000자까지만 받는다
    @Test
    void answerLongerThan1000_is400_butExactly1000IsAllowed() {
        Message exactly = answer(conversationId, "  " + "가".repeat(1000) + "  ");
        Message tooLong = answer(conversationId, "가".repeat(1001));

        assertThat(errorOf(memberId, characterId, exactly.getId())).isNull();
        assertThat(errorOf(memberId, characterId, tooLong.getId())).isEqualTo(ErrorCode.VOICE_NOT_SUPPORTED);
    }

    // 이모지처럼 두 칸을 쓰는 글자도 한 글자로 센다 (FastAPI와 같은 기준)
    @Test
    void emojiCountsAsOneCharacter() {
        Message emoji = answer(conversationId, "😀".repeat(1000));

        assertThat(errorOf(memberId, characterId, emoji.getId())).isNull();
    }

    // ── ③ 403: 음성 플랜이 아님 ─────────────────────────────

    @Test
    void freeMember_is403() {
        Long freeMemberId = createMember();
        Long freeConversationId = conversationRepository.saveAndFlush(
                new Conversation(freeMemberId, characterId)).getId();
        Message message = answer(freeConversationId, "반가워");

        assertThat(errorOf(freeMemberId, characterId, message.getId())).isEqualTo(ErrorCode.VOICE_PLAN_REQUIRED);
    }

    @Test
    void maxMember_isAllowed() {
        Long maxMemberId = createMember();
        subscribe(maxMemberId, "MAX");
        Long maxConversationId = conversationRepository.saveAndFlush(
                new Conversation(maxMemberId, characterId)).getId();
        Message message = answer(maxConversationId, "반가워");

        assertThat(errorOf(maxMemberId, characterId, message.getId())).isNull();
    }

    // 확인 순서: 음성 미지원(400)이 플랜(403)보다 먼저
    @Test
    void freeMemberAndCharacterWithoutVoice_is400First() {
        Long freeMemberId = createMember();
        Long freeConversationId = conversationRepository.saveAndFlush(
                new Conversation(freeMemberId, characterId)).getId();
        Message message = answer(freeConversationId, "반가워");
        sql("UPDATE characters SET voice_id = NULL WHERE id = ?", characterId);

        assertThat(errorOf(freeMemberId, characterId, message.getId())).isEqualTo(ErrorCode.VOICE_NOT_SUPPORTED);
    }
}
