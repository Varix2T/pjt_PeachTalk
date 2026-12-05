package com.peachfive.peachtalk.voice.service;

import com.peachfive.peachtalk.character.entity.Character;
import com.peachfive.peachtalk.character.repository.CharacterRepository;
import com.peachfive.peachtalk.chat.entity.Conversation;
import com.peachfive.peachtalk.chat.entity.Message;
import com.peachfive.peachtalk.chat.entity.MessageRole;
import com.peachfive.peachtalk.chat.entity.MessageStatus;
import com.peachfive.peachtalk.chat.repository.ConversationRepository;
import com.peachfive.peachtalk.chat.repository.MessageRepository;
import com.peachfive.peachtalk.common.exception.BusinessException;
import com.peachfive.peachtalk.common.exception.ErrorCode;
import com.peachfive.peachtalk.common.storage.ImageStorage;
import com.peachfive.peachtalk.common.storage.StoredImage;
import com.peachfive.peachtalk.subscription.entity.UsageType;
import com.peachfive.peachtalk.subscription.service.UsageService;
import com.peachfive.peachtalk.voice.dto.AiTtsRequest;
import com.peachfive.peachtalk.voice.dto.VoiceStateResponse;
import com.peachfive.peachtalk.voice.entity.MessageVoice;
import com.peachfive.peachtalk.voice.repository.MessageVoiceRepository;
import com.peachfive.peachtalk.voice.service.VoiceSynthesisService.SynthesisJob;
import java.time.Clock;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.time.temporal.ChronoUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * AI 답변 음성 (S15P31C109-315, Notion VOICE-1~3).
 *
 * 세 API가 같은 순서로 확인한다 (checkTarget):
 *   ① 로그인 회원 본인 대화방의 정상 ASSISTANT 메시지인가 → 아니면 404 NOT_FOUND
 *      (없는 메시지·남의 메시지·사용자 메시지·차단된 메시지 모두 같은 응답. 있는지 알리지 않는다)
 *   ② 음성으로 만들 수 있는가 (캐릭터 이벤트 공지가 아님(418), 캐릭터 voice_id 있음, 답변 1000자 이하) → 아니면 400 VOICE_NOT_SUPPORTED
 *   ③ 지금 플랜에 음성 한도(TTS_DAILY)가 있는가 → 없으면(FREE) 403 VOICE_PLAN_REQUIRED
 */
@Service
public class VoiceService {

    private static final Logger log = LoggerFactory.getLogger(VoiceService.class);

    // FastAPI POST /tts가 받는 본문 최대 길이 (앞뒤 공백 제거 후, 글자 수)
    static final int MAX_TEXT_LENGTH = 1000;

    private final ConversationRepository conversationRepository;
    private final MessageRepository messageRepository;
    private final CharacterRepository characterRepository;
    private final MessageVoiceRepository messageVoiceRepository;
    private final UsageService usageService;
    private final VoiceSynthesisService voiceSynthesisService;
    private final ImageStorage storage;
    private final VoiceStateReader voiceStateReader;
    private final Clock clock;
    private final Duration retryAfter;

    public VoiceService(ConversationRepository conversationRepository,
                        MessageRepository messageRepository,
                        CharacterRepository characterRepository,
                        MessageVoiceRepository messageVoiceRepository,
                        UsageService usageService,
                        VoiceSynthesisService voiceSynthesisService,
                        ImageStorage storage,
                        VoiceStateReader voiceStateReader,
                        Clock clock,
                        @Value("${peachtalk.voice.retry-after}") Duration retryAfter) {
        this.conversationRepository = conversationRepository;
        this.messageRepository = messageRepository;
        this.characterRepository = characterRepository;
        this.messageVoiceRepository = messageVoiceRepository;
        this.usageService = usageService;
        this.voiceSynthesisService = voiceSynthesisService;
        this.storage = storage;
        this.voiceStateReader = voiceStateReader;
        this.clock = clock;
        this.retryAfter = retryAfter;
    }

    /**
     * VOICE-1 음성 요청. 응답 voiceState가 ready면 200, generating이면 202 (컨트롤러가 정한다).
     *
     *   이미 만든 음성(READY) → ready. 합성·차감 없음 (오늘 한도를 다 썼어도 받을 수 있다)
     *   합성 중(기준 시간 안) → generating. 새로 합성하지 않음
     *   처음·실패·멈춘 합성 → ① 차감(tts:{messageId}) ② GENERATING 차지 ③ 백그라운드 합성 시작 → generating
     *
     * 메서드 전체를 트랜잭션으로 묶지 않는다. 차감과 상태 차지는 각자 바로 커밋되어야
     * 백그라운드 합성이 그 행을 읽을 수 있고, 차감 행 잠금을 오래 붙잡지 않는다 (UsageService 참고).
     *
     * 동시 요청: 같은 답변의 차감 키가 같아서 사용량은 한 번만 늘고, 상태 차지는 조건부 SQL이라 한 요청만 성공한다.
     * 차지에 실패한 요청은 이미 진행 중인 합성의 상태를 그대로 돌려준다 (차감은 그 합성의 것이라 환불하지 않는다).
     * 한도 초과면 429 USAGE_LIMIT_EXCEEDED이고 아무것도 남지 않는다.
     */
    public VoiceStateResponse requestVoice(Long memberId, Long characterId, Long messageId) {
        VoiceTarget target = checkTarget(memberId, characterId, messageId);

        MessageVoice current = messageVoiceRepository.findById(messageId).orElse(null);
        if (current != null) {
            VoiceStateResponse response = toResponse(current);
            if (!VoiceStateResponse.FAILED.equals(response.voiceState())) {
                return response;   // ready 또는 진행 중인 generating
            }
        }

        // 숨긴 캐릭터는 새로 합성하지 않는다 (S15P31C109-404). 이미 만든 음성은 위에서 그대로 돌려줘 다시 들을 수 있다
        // 차감 전에 막아 한도가 줄지 않게 한다
        if (characterRepository.findById(characterId).map(Character::isHidden).orElse(false)) {
            throw new BusinessException(ErrorCode.CHARACTER_HIDDEN);
        }

        // 마이크로초로 자른다: DB(TIMESTAMPTZ)에 저장된 값과 같아야 결과 반영 때 같은 요청인지 비교할 수 있다
        OffsetDateTime requestedAt = OffsetDateTime.now(clock).truncatedTo(ChronoUnit.MICROS);
        usageService.charge(memberId, UsageType.TTS, VoiceSynthesisService.usageKey(messageId));

        boolean claimed;
        try {
            claimed = messageVoiceRepository.insertGeneratingIfAbsent(messageId, target.voiceId(), requestedAt) == 1
                    || messageVoiceRepository.restartIfRetryable(messageId, target.voiceId(), requestedAt, staleBefore()) == 1;
        } catch (RuntimeException e) {
            // 상태를 남기지 못했으면 합성도 시작하지 않으므로 방금 차감을 돌려준다
            usageService.refund(memberId, UsageType.TTS, VoiceSynthesisService.usageKey(messageId));
            throw e;
        }
        if (!claimed) {
            // 그사이 다른 요청이 합성을 시작했거나 끝냈다
            return messageVoiceRepository.findById(messageId)
                    .map(this::toResponse)
                    .orElse(VoiceStateResponse.generating(messageId, retryAfter.toMillis()));
        }

        voiceSynthesisService.start(new SynthesisJob(memberId, toTtsRequest(target), requestedAt));
        return VoiceStateResponse.generating(messageId, retryAfter.toMillis());
    }

    /**
     * VOICE-2 음성 상태 조회. 상태만 알려 주고 합성을 시작하지 않는다 (앱이 폴링해도 안전).
     * 합성 중인데 기준 시간보다 오래됐으면(서버 재시작 등으로 멈춤) failed로 알려 준다 → 앱이 다시 요청할 수 있다
     */
    @Transactional(readOnly = true)
    public VoiceStateResponse getVoice(Long memberId, Long characterId, Long messageId) {
        checkTarget(memberId, characterId, messageId);
        return messageVoiceRepository.findById(messageId)
                .map(this::toResponse)
                .orElse(VoiceStateResponse.of(messageId, VoiceStateResponse.NONE));
    }

    /**
     * VOICE-3 음성 파일. 저장소(비공개 S3 chat-audio/)에서 읽어 그대로 전달한다. 차감하지 않는다.
     * ready가 아니면(요청 전·합성 중·실패) 409 VOICE_NOT_READY.
     * ready인데 파일을 읽지 못하면(저장소 장애·파일 없음) 503 SERVICE_UNAVAILABLE. 저장소가 닿지 않을 때는 저장소가 503을 던진다
     */
    @Transactional(readOnly = true)
    public StoredImage getAudio(Long memberId, Long characterId, Long messageId) {
        checkTarget(memberId, characterId, messageId);
        MessageVoice voice = messageVoiceRepository.findById(messageId)
                .filter(MessageVoice::isReady)
                .orElseThrow(() -> new BusinessException(ErrorCode.VOICE_NOT_READY));
        return storage.read(voice.getStorageKey())
                .orElseThrow(() -> {
                    log.error("ready 음성의 파일이 저장소에 없음: messageId={}, key={}", messageId, voice.getStorageKey());
                    return new BusinessException(ErrorCode.SERVICE_UNAVAILABLE);
                });
    }

    // 세 API 공통 확인 ①②③. 통과하면 합성에 필요한 값을 돌려준다
    VoiceTarget checkTarget(Long memberId, Long characterId, Long messageId) {
        Conversation conversation = conversationRepository.findByMemberIdAndCharacterId(memberId, characterId)
                .orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND));
        Message message = messageRepository.findById(messageId)
                .filter(m -> m.getConversationId().equals(conversation.getId()))
                .filter(m -> m.getRole() == MessageRole.ASSISTANT)
                .filter(m -> m.getStatus() == MessageStatus.NORMAL)
                .orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND));
        Character character = characterRepository.findById(characterId)
                .orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND));

        String voiceId = character.getVoiceId();
        // 캐릭터 이벤트 공지(S15P31C109-418)는 관리자가 쓴 공지 문구라 음성으로 만들지 않는다. 앱도 음성 버튼을 숨긴다
        if (message.getCharacterEventId() != null
                || voiceId == null || voiceId.isBlank() || !fitsTtsLength(message.getText())) {
            throw new BusinessException(ErrorCode.VOICE_NOT_SUPPORTED);
        }
        if (!usageService.isAvailable(memberId, UsageType.TTS)) {
            throw new BusinessException(ErrorCode.VOICE_PLAN_REQUIRED);
        }
        return new VoiceTarget(memberId, characterId, message, voiceId);
    }

    // FastAPI(Python)는 앞뒤 공백을 지운 뒤 글자 수를 센다. 이모지처럼 두 칸을 쓰는 글자도 한 글자로 맞춰 센다
    private static boolean fitsTtsLength(String text) {
        String stripped = text.strip();
        return stripped.codePointCount(0, stripped.length()) <= MAX_TEXT_LENGTH;
    }

    // 상태 판정은 채팅 메시지 응답과 같은 규칙(VoiceStateReader)을 쓴다. generating에만 다시 물어볼 시간을 붙인다
    private VoiceStateResponse toResponse(MessageVoice voice) {
        String state = voiceStateReader.stateOf(voice);
        return VoiceStateResponse.GENERATING.equals(state)
                ? VoiceStateResponse.generating(voice.getMessageId(), retryAfter.toMillis())
                : VoiceStateResponse.of(voice.getMessageId(), state);
    }

    // 저장된 답변의 본문·감정과 캐릭터 음성 ID로 FastAPI 요청을 만든다
    private static AiTtsRequest toTtsRequest(VoiceTarget target) {
        Message message = target.message();
        return new AiTtsRequest(
                target.memberId(),
                target.characterId(),
                message.getId(),
                message.getText(),
                message.getEmotion() == null ? null : message.getEmotion().toJson(),
                target.voiceId());
    }

    // 이 시각보다 먼저 요청된 GENERATING은 멈춘 것으로 본다 (다시 합성할 수 있는 기준. 상태 판정과 같은 값)
    OffsetDateTime staleBefore() {
        return voiceStateReader.staleBefore();
    }

    // 확인을 통과한 음성 요청 대상. 합성 요청(AiTtsRequest)을 만들 때 쓴다
    record VoiceTarget(Long memberId, Long characterId, Message message, String voiceId) {
    }
}
