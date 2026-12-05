package com.peachfive.peachtalk.chat.service;

import com.peachfive.peachtalk.character.entity.Character;
import com.peachfive.peachtalk.character.entity.CharacterGroup;
import com.peachfive.peachtalk.character.repository.CharacterGroupRepository;
import com.peachfive.peachtalk.character.repository.CharacterRepository;
import com.peachfive.peachtalk.chat.dto.AiChatRequest;
import com.peachfive.peachtalk.chat.dto.AiChatRequest.AiMessage;
import com.peachfive.peachtalk.chat.dto.AiChatRequest.Persona;
import com.peachfive.peachtalk.chat.dto.AiChatResponse;
import com.peachfive.peachtalk.chat.dto.ChatMessageResponse;
import com.peachfive.peachtalk.chat.dto.SendMessageRequest;
import com.peachfive.peachtalk.chat.dto.SendMessageResponse;
import com.peachfive.peachtalk.chat.entity.Conversation;
import com.peachfive.peachtalk.chat.entity.Message;
import com.peachfive.peachtalk.chat.entity.MessageEmotion;
import com.peachfive.peachtalk.chat.entity.MessageRole;
import com.peachfive.peachtalk.chat.entity.MessageStatus;
import com.peachfive.peachtalk.chat.repository.MessageRepository;
import com.peachfive.peachtalk.common.exception.BusinessException;
import com.peachfive.peachtalk.common.exception.ErrorCode;
import com.peachfive.peachtalk.photocard.dto.PhotocardResponse;
import com.peachfive.peachtalk.photocard.service.PhotocardAlbumService;
import com.peachfive.peachtalk.photocard.service.PhotocardDrawService;
import com.peachfive.peachtalk.subscription.entity.UsageType;
import com.peachfive.peachtalk.subscription.service.UsageService;
import com.peachfive.peachtalk.user.entity.Member;
import com.peachfive.peachtalk.user.repository.MemberRepository;
import java.util.List;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.Limit;
import org.springframework.stereotype.Service;

/**
 * 메시지 전송. 채팅 흐름 그림(docs/architecture/chat-flow_latest.png)의 메인 API 단계를 따른다.
 * FastAPI 호출이 DB 트랜잭션을 붙잡지 않도록 메서드 전체에는 @Transactional을 걸지 않는다.
 * 저장은 각각 바로 커밋되므로, FastAPI가 실패해도 사용자 메시지는 남는다.
 */
@Service
public class ChatService {

    private static final Logger log = LoggerFactory.getLogger(ChatService.class);

    // FastAPI에 보낼 대화 이력 개수: 최근 20턴(메시지 40개). S15P31C109-118 계약
    private static final int AI_HISTORY_LIMIT = 40;

    private final CharacterRepository characterRepository;
    private final CharacterGroupRepository characterGroupRepository;
    private final MessageRepository messageRepository;
    private final MemberRepository memberRepository;
    private final ConversationService conversationService;
    private final ChatReadService chatReadService;
    private final ChatReplyLock chatReplyLock;
    private final AiClient aiClient;
    private final UsageService usageService;
    private final PhotocardDrawService photocardDrawService;
    private final PhotocardAlbumService photocardAlbumService;

    public ChatService(CharacterRepository characterRepository, CharacterGroupRepository characterGroupRepository,
                       MessageRepository messageRepository, MemberRepository memberRepository,
                       ConversationService conversationService, ChatReadService chatReadService,
                       ChatReplyLock chatReplyLock, AiClient aiClient, UsageService usageService,
                       PhotocardDrawService photocardDrawService, PhotocardAlbumService photocardAlbumService) {
        this.characterRepository = characterRepository;
        this.characterGroupRepository = characterGroupRepository;
        this.messageRepository = messageRepository;
        this.memberRepository = memberRepository;
        this.conversationService = conversationService;
        this.chatReadService = chatReadService;
        this.chatReplyLock = chatReplyLock;
        this.aiClient = aiClient;
        this.usageService = usageService;
        this.photocardDrawService = photocardDrawService;
        this.photocardAlbumService = photocardAlbumService;
    }

    public SendMessageResponse sendMessage(Long memberId, Long characterId, SendMessageRequest request) {
        Character character = characterRepository.findById(characterId)
                .orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND));
        // 숨긴 캐릭터와는 새로 대화하지 않는다 (S15P31C109-404). 대화방·잠금·한도 차감 전에 막아 아무것도 남지 않게 한다
        if (character.isHidden()) {
            throw new BusinessException(ErrorCode.CHARACTER_HIDDEN);
        }
        Conversation conversation = conversationService.open(memberId, character);

        // 답변 생성 중이면 저장도 FastAPI 호출도 하지 않고 409 (S15P31C109-215)
        if (!chatReplyLock.tryLock(conversation.getId(), request.clientMessageId())) {
            // 배치가 선제발화(279)나 캐릭터 이벤트 메시지(418)를 넣는 중이면 코드를 구분해
            // 앱이 "캐릭터가 먼저 말 거는 중"으로 보여 주고 잠시 뒤 다시 보낸다
            throw new BusinessException(chatReplyLock.isHeldByBatch(conversation.getId())
                    ? ErrorCode.CHAT_PROACTIVE_IN_PROGRESS
                    : ErrorCode.CHAT_REPLY_IN_PROGRESS);
        }
        try {
            return reply(memberId, character, conversation, request);
        } finally {
            // 정상·차단·오류 모두 바로 풀어 다음 메시지를 보낼 수 있게 한다
            chatReplyLock.unlock(conversation.getId(), request.clientMessageId());
        }
    }

    private SendMessageResponse reply(Long memberId, Character character, Conversation conversation,
                                      SendMessageRequest request) {
        // 같은 clientMessageId로 다시 온 요청(재시도)은 저장된 상태를 보고 처리한다 (S15P31C109-216)
        Optional<Message> retried = messageRepository
                .findByConversationIdAndClientMessageId(conversation.getId(), request.clientMessageId());
        if (retried.isPresent()) {
            return retry(memberId, character, conversation, retried.get(), request);
        }
        return chargeAndAnswer(memberId, character, conversation, null, request);
    }

    // 재시도 처리 (설계 문서 2절 표). 사용자 메시지는 다시 저장하지 않는다
    // - 차단된 메시지: 다시 검사하지 않고 저장된 차단 결과로 응답 (차감 없음)
    // - 바로 뒤에 AI 답변이 있음: FastAPI를 부르지 않고 저장된 두 메시지로 응답 (처음 성공했을 때와 같은 본문, 차감 없음)
    // - 답변 없음(지난번 시간 초과·오류): 같은 메시지 ID로 FastAPI만 다시 호출. ID가 같아야 기억 작업이 중복되지 않는다
    //   지난번 실패 때 환불됐으므로 다시 차감한다
    private SendMessageResponse retry(Long memberId, Character character, Conversation conversation,
                                      Message userMessage, SendMessageRequest request) {
        if (userMessage.getStatus() == MessageStatus.BLOCKED) {
            throw new BusinessException(ErrorCode.MESSAGE_BLOCKED);
        }
        Optional<Message> next = messageRepository
                .findFirstByConversationIdAndIdGreaterThanOrderByIdAsc(conversation.getId(), userMessage.getId());
        if (next.isPresent() && next.get().getRole() == MessageRole.ASSISTANT) {
            int remaining = usageService.getRemaining(memberId, UsageType.CHAT);
            return toResponse(request.clientMessageId(), character.getId(), userMessage, next.get(), remaining,
                    null);
        }
        return chargeAndAnswer(memberId, character, conversation, userMessage, request);
    }

    // 하루 대화 한도 차감 → (새 메시지면) 사용자 메시지 저장 → FastAPI 답변 (S15P31C109-222)
    // - 차감은 저장 전에 한다: 한도를 넘으면 429이고 사용자 메시지도 남지 않는다
    // - 정상 답변을 받지 못하면(가드레일 입력·출력 차단, 시간 초과, FastAPI 오류, 그 밖의 오류) 환불한다
    //   → 정상 답변을 받은 메시지만 1회로 센다
    // - 차감·환불은 각자 바로 커밋되는 짧은 트랜잭션이라 FastAPI를 기다리는 동안 사용량 행을 잠그지 않는다
    // existingUserMessage: 재시도면 저장된 사용자 메시지, 새 메시지면 null
    private SendMessageResponse chargeAndAnswer(Long memberId, Character character, Conversation conversation,
                                                Message existingUserMessage, SendMessageRequest request) {
        String usageKey = chatUsageKey(conversation.getId(), request.clientMessageId());
        int remaining = usageService.charge(memberId, UsageType.CHAT, usageKey);
        try {
            Message userMessage = existingUserMessage != null
                    ? existingUserMessage
                    : messageRepository.save(
                            Message.user(conversation.getId(), request.text(), request.clientMessageId()));
            return answer(memberId, character, conversation, userMessage, request.clientMessageId(), remaining);
        } catch (RuntimeException e) {
            refundQuietly(memberId, usageKey, e);
            throw e;
        }
    }

    // 환불이 실패해도(DB 장애 등) 앱에는 원래 오류(차단·시간 초과 등)를 보낸다. 환불 실패는 로그로 남긴다
    private void refundQuietly(Long memberId, String usageKey, RuntimeException cause) {
        try {
            usageService.refund(memberId, UsageType.CHAT, usageKey);
        } catch (RuntimeException refundError) {
            log.error("대화 한도 환불 실패 memberId={} key={}", memberId, usageKey, refundError);
            cause.addSuppressed(refundError);
        }
    }

    // 차감 기록의 요청 키. clientMessageId는 대화방 안에서만 고유해서 대화방 ID를 함께 쓴다
    private static String chatUsageKey(Long conversationId, String clientMessageId) {
        return "chat:" + conversationId + ":" + clientMessageId;
    }

    // FastAPI에 답변을 요청하고 결과를 저장한다
    private SendMessageResponse answer(Long memberId, Character character, Conversation conversation,
                                       Message userMessage, String clientMessageId, int remainingQuota) {
        AiChatResponse response = aiClient.chat(toAiRequest(memberId, character, userMessage));
        if (AiChatResponse.BLOCKED.equals(response.result())) {
            handleBlocked(response.blocked(), userMessage);
        }
        if (!AiChatResponse.ANSWER.equals(response.result())) {
            throw new BusinessException(ErrorCode.AI_SERVICE_ERROR);
        }
        Message aiMessage = messageRepository.save(new Message(conversation.getId(), MessageRole.ASSISTANT,
                response.answer().text(), MessageEmotion.from(response.answer().emotion())));
        chatReadService.markReadUpTo(conversation.getId(), aiMessage.getId()); // 정상 응답 받고 ai 메시지 저장했으면 그 메시지는 읽음 처리
        PhotocardResponse acquiredPhotocard = drawPhotocardQuietly(memberId, character.getId());

        return toResponse(clientMessageId, character.getId(), userMessage, aiMessage, remainingQuota,
                acquiredPhotocard);
    }

    // 정상 답변 1회마다 포토카드 대화 횟수를 올리고, 50번째마다 한 장을 뽑아 준다 (S15P31C109-379)
    // 재시도로 저장된 답을 다시 돌려줄 때는 부르지 않으므로 같은 메시지를 두 번 세지 않는다
    // 포토카드 쪽이 실패해도 대화는 이미 저장됐으므로 답변은 그대로 보낸다. 실패는 로그로 남긴다
    // 돌려주는 값: 이번에 얻은 카드. 얻지 못했으면 null (앱의 획득 알림용, S15P31C109-380)
    private PhotocardResponse drawPhotocardQuietly(Long memberId, Long characterId) {
        try {
            return photocardDrawService.countAndDraw(memberId, characterId)
                    .flatMap(photocardId -> photocardAlbumService.getOwned(memberId, photocardId))
                    .orElse(null);
        } catch (RuntimeException e) {
            log.error("포토카드 획득 판정 실패 memberId={} characterId={}", memberId, characterId, e);
            return null;
        }
    }

    private static SendMessageResponse toResponse(String clientMessageId, Long characterId,
                                                  Message userMessage, Message aiMessage, int remainingQuota,
                                                  PhotocardResponse acquiredPhotocard) {
        // 음성 상태는 none: 방금 만든 답변이라 아직 음성을 요청할 수 없다 (재시도 응답의 답변도 앱이 ID를 처음 받는 시점이다)
        return new SendMessageResponse(
                clientMessageId,
                ChatMessageResponse.from(userMessage, characterId),
                ChatMessageResponse.from(aiMessage, characterId),
                remainingQuota,
                acquiredPhotocard);
    }

    // INPUT: 사용자 메시지를 차단 상태로 바꾼다 (이후 대화 이력에서 빠진다)
    // OUTPUT: 사용자 메시지는 그대로 두고 AI 답변만 저장하지 않는다
    // blocked.message는 관리자용 설명이라 앱에 보내지 않는다
    private void handleBlocked(AiChatResponse.Blocked blocked, Message userMessage) {
        if (blocked != null && "INPUT".equals(blocked.stage())) {
            userMessage.block();
            messageRepository.save(userMessage);
            throw new BusinessException(ErrorCode.MESSAGE_BLOCKED);
        }
        throw new BusinessException(ErrorCode.AI_REPLY_BLOCKED);
    }

    private AiChatRequest toAiRequest(Long memberId, Character character, Message userMessage) {
        List<AiMessage> history = messageRepository
                .findByConversationIdAndStatusAndIdLessThanOrderByIdDesc(
                        userMessage.getConversationId(), MessageStatus.NORMAL, userMessage.getId(),
                        Limit.of(AI_HISTORY_LIMIT))
                .reversed().stream()   // 최신순으로 가져왔으니 뒤집어서 오래된 순으로
                .map(AiMessage::from)
                .toList();
        return new AiChatRequest(memberId, character.getId(), AiMessage.from(userMessage), history,
                toPersona(character, memberId));
    }

    // profile 조립(그룹 세계관 + 캐릭터 프로필 + 대화 상대 닉네임)은 Persona.of (common). 배치 선제발화와 같은 코드를 쓴다 (272·279)
    private Persona toPersona(Character character, Long memberId) {
        CharacterGroup group = characterGroupRepository.findById(character.getGroupId())
                .orElseThrow(() -> new BusinessException(ErrorCode.INTERNAL_ERROR));
        Member member = memberRepository.findById(memberId)
                .orElseThrow(() -> new BusinessException(ErrorCode.INTERNAL_ERROR));
        return Persona.of(group, character, member);
    }
}
