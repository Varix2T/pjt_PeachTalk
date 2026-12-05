package com.peachfive.peachtalk.chat.service;

import com.peachfive.peachtalk.character.repository.CharacterRepository;
import com.peachfive.peachtalk.chat.dto.ChatMessageResponse;
import com.peachfive.peachtalk.chat.dto.MessagePageResponse;
import com.peachfive.peachtalk.chat.entity.Message;
import com.peachfive.peachtalk.chat.repository.ConversationRepository;
import com.peachfive.peachtalk.chat.repository.MessageRepository;
import com.peachfive.peachtalk.common.exception.BusinessException;
import com.peachfive.peachtalk.common.exception.ErrorCode;
import java.util.List;
import org.springframework.stereotype.Service;

/**
 * 대화 검색. 로그인 회원 × 캐릭터의 대화방 안에서만 찾는다 (이력 조회와 같은 방식).
 * 사용자·AI 메시지를 모두 찾고, 차단된 메시지는 뺀다. 결과는 최신순.
 */
@Service
public class ChatSearchService {

    private static final int DEFAULT_LIMIT = 20;
    private static final int MAX_LIMIT = 50;

    private final CharacterRepository characterRepository;
    private final ConversationRepository conversationRepository;
    private final MessageRepository messageRepository;
    private final ChatMessageAssembler chatMessageAssembler;

    public ChatSearchService(CharacterRepository characterRepository,
                             ConversationRepository conversationRepository,
                             MessageRepository messageRepository,
                             ChatMessageAssembler chatMessageAssembler) {
        this.characterRepository = characterRepository;
        this.conversationRepository = conversationRepository;
        this.messageRepository = messageRepository;
        this.chatMessageAssembler = chatMessageAssembler;
    }

    // cursor가 없으면 최신 메시지부터, 있으면 그 ID보다 오래된 메시지부터 limit개
    public MessagePageResponse search(Long memberId, Long characterId, String query, Long cursor, Integer limit) {
        String keyword = query == null ? "" : query.strip();   // 앞뒤 공백은 빼고 찾는다
        if (keyword.isEmpty()) {
            throw new BusinessException(ErrorCode.INVALID_REQUEST);
        }
        if (!characterRepository.existsById(characterId)) {
            throw new BusinessException(ErrorCode.NOT_FOUND);
        }
        int size = limit == null ? DEFAULT_LIMIT : Math.clamp(limit, 1, MAX_LIMIT);

        // 아직 대화방을 연 적이 없으면 검색 결과도 없다
        return conversationRepository.findByMemberIdAndCharacterId(memberId, characterId)
                .map(conversation -> toPage(conversation.getId(), characterId, escapeLike(keyword), cursor, size))
                .orElse(new MessagePageResponse(List.of(), null));
    }

    private MessagePageResponse toPage(Long conversationId, Long characterId, String keyword, Long cursor, int size) {
        // 한 개 더 가져와서, 남는 게 있으면 더 오래된 결과가 있다는 뜻 (이력 조회와 같은 방식)
        List<Message> newestFirst = messageRepository.searchByText(
                conversationId, keyword, cursor == null ? Long.MAX_VALUE : cursor, size + 1);
        boolean hasMore = newestFirst.size() > size;
        List<Message> page = hasMore ? newestFirst.subList(0, size) : newestFirst;

        // 이력 조회와 달리 뒤집지 않는다: 검색 결과는 최신순으로 보여 준다
        List<ChatMessageResponse> items = chatMessageAssembler.toResponses(page, characterId);
        String nextCursor = hasMore ? items.getLast().id() : null;
        return new MessagePageResponse(items, nextCursor);
    }

    // ILIKE에서 %(아무 글자 여러 개)와 _(아무 글자 하나)는 와일드카드라서, 글자 그대로 찾도록 앞에 \를 붙인다
    // \ 자체도 이스케이프 문자라 가장 먼저 바꾼다
    private static String escapeLike(String keyword) {
        return keyword.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
    }
}
