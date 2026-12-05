package com.peachfive.peachtalk.chat.service;

import com.peachfive.peachtalk.character.entity.Character;
import com.peachfive.peachtalk.character.entity.CharacterImage;
import com.peachfive.peachtalk.character.repository.CharacterImageRepository;
import com.peachfive.peachtalk.character.repository.CharacterRepository;
import com.peachfive.peachtalk.chat.dto.ChatMessageResponse;
import com.peachfive.peachtalk.chat.dto.ChatSessionResponse;
import com.peachfive.peachtalk.chat.entity.Conversation;
import com.peachfive.peachtalk.chat.entity.Message;
import com.peachfive.peachtalk.chat.entity.MessageStatus;
import com.peachfive.peachtalk.chat.repository.ConversationRepository;
import com.peachfive.peachtalk.chat.repository.MessageRepository;
import com.peachfive.peachtalk.common.exception.BusinessException;
import com.peachfive.peachtalk.common.exception.ErrorCode;
import com.peachfive.peachtalk.common.storage.ImageStorage;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.data.domain.Limit;
import org.springframework.stereotype.Service;

/**
 * 대화 목록. 로그인 회원의 대화방을 최근 대화 순으로 돌려준다.
 * 대화방은 캐릭터 수만큼만 생기므로 페이지로 나누지 않고, 대화방마다 마지막 메시지·안 읽은 수를 따로 조회한다.
 * 대화방 열기('대화하기')도 목록의 대화방 한 개와 같은 모양으로 돌려주므로 여기서 함께 처리한다.
 */
@Service
public class ChatListService {

    private final CharacterRepository characterRepository;
    private final ConversationRepository conversationRepository;
    private final MessageRepository messageRepository;
    private final ConversationService conversationService;
    private final ChatReadService chatReadService;
    private final ChatMessageAssembler chatMessageAssembler;
    private final CharacterImageRepository characterImageRepository;
    private final ImageStorage imageStorage;

    public ChatListService(CharacterRepository characterRepository,
                           ConversationRepository conversationRepository,
                           MessageRepository messageRepository,
                           ConversationService conversationService,
                           ChatReadService chatReadService,
                           ChatMessageAssembler chatMessageAssembler,
                           CharacterImageRepository characterImageRepository,
                           ImageStorage imageStorage) {
        this.characterRepository = characterRepository;
        this.conversationRepository = conversationRepository;
        this.messageRepository = messageRepository;
        this.conversationService = conversationService;
        this.chatReadService = chatReadService;
        this.chatMessageAssembler = chatMessageAssembler;
        this.characterImageRepository = characterImageRepository;
        this.imageStorage = imageStorage;
    }

    public List<ChatSessionResponse> getChats(Long memberId) {
        return toSessions(conversationRepository.findByMemberId(memberId)).stream()
                .sorted(Comparator.comparing(ChatSessionResponse::updatedAt).reversed())   // 최근 대화가 위로
                .toList();
    }

    // '대화하기': 처음이면 대화방과 캐릭터의 최초 메시지를 만들고, 이미 있으면 그대로 돌려준다 (여러 번 불러도 늘지 않음)
    // 숨긴 캐릭터 (S15P31C109-404): 앱은 대화방에 들어갈 때마다 이 API를 부르므로,
    // 이미 있는 대화방은 그대로 열어 주고(읽기 전용) 새 대화방만 409 CHARACTER_HIDDEN으로 막는다
    public ChatSessionResponse open(Long memberId, Long characterId) {
        Character character = characterRepository.findById(characterId)
                .orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND));
        if (character.isHidden()) {
            Conversation existing = conversationRepository.findByMemberIdAndCharacterId(memberId, characterId)
                    .orElseThrow(() -> new BusinessException(ErrorCode.CHARACTER_HIDDEN));
            return toSessions(List.of(existing)).getFirst();
        }
        return toSessions(List.of(conversationService.open(memberId, character))).getFirst();
    }

    // 대화방마다 마지막 메시지를 찾은 뒤, 그 메시지들의 음성 상태는 한 번에 읽는다
    private List<ChatSessionResponse> toSessions(List<Conversation> conversations) {
        Map<Long, Message> lastMessages = new HashMap<>();   // 대화방 ID → 마지막 메시지 (없으면 빠짐)
        for (Conversation conversation : conversations) {
            messageRepository.findByConversationIdAndStatusAndIdLessThanOrderByIdDesc(
                            conversation.getId(), MessageStatus.NORMAL, Long.MAX_VALUE, Limit.of(1))
                    .stream()
                    .findFirst()
                    .ifPresent(message -> lastMessages.put(conversation.getId(), message));
        }
        ChatMessageAssembler.Extras extras = chatMessageAssembler.extrasOf(lastMessages.values());

        // 캐릭터 이름·숨김 여부와 대표 사진을 대화방마다 따로 읽지 않고 한 번에 읽는다 (404)
        List<Long> characterIds = conversations.stream().map(Conversation::getCharacterId).distinct().toList();
        Map<Long, Character> characters = characterRepository.findAllById(characterIds).stream()
                .collect(Collectors.toMap(Character::getId, Function.identity()));
        Map<Long, String> profileImageUrls = profileImageUrls(characterIds);

        return conversations.stream()
                .map(conversation -> toSession(conversation, characters.get(conversation.getCharacterId()),
                        profileImageUrls.get(conversation.getCharacterId()),
                        lastMessages.get(conversation.getId()), extras))
                .toList();
    }

    // 캐릭터 ID → 대표 사진 주소 (갤러리 1순위, 캐릭터 목록의 profileImageUrl과 같은 규칙). 사진이 없으면 빠진다
    private Map<Long, String> profileImageUrls(List<Long> characterIds) {
        if (characterIds.isEmpty()) {
            return Map.of();
        }
        Map<Long, String> urls = new HashMap<>();
        // sort_order·id 순으로 오므로 캐릭터마다 처음 만나는 갤러리 사진이 1순위다
        for (CharacterImage image : characterImageRepository.findByCharacterIdInOrderBySortOrderAscIdAsc(characterIds)) {
            if (image.isGallery()) {
                urls.putIfAbsent(image.getCharacterId(), imageStorage.toUrl(image.getImageKey()));
            }
        }
        return urls;
    }

    // character: 외래키라 반드시 있지만, 못 찾으면 이름·사진을 비우고 숨김으로 보지 않는다
    private ChatSessionResponse toSession(Conversation conversation, Character character, String profileImageUrl,
                                          Message last, ChatMessageAssembler.Extras extras) {
        ChatMessageResponse lastMessage = last == null
                ? null
                : chatMessageAssembler.toResponse(last, conversation.getCharacterId(), extras);
        return new ChatSessionResponse(
                String.valueOf(conversation.getCharacterId()),
                character == null ? null : character.getName(),
                profileImageUrl,
                character != null && character.isHidden(),
                lastMessage,
                chatReadService.countUnread(conversation),
                lastMessage != null ? lastMessage.createdAt() : conversation.getCreatedAt());
    }
}
