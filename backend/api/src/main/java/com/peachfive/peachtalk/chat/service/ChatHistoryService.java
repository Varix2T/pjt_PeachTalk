package com.peachfive.peachtalk.chat.service;

import com.peachfive.peachtalk.character.repository.CharacterRepository;
import com.peachfive.peachtalk.chat.dto.ChatContextResponse;
import com.peachfive.peachtalk.chat.dto.ChatMessageResponse;
import com.peachfive.peachtalk.chat.dto.MessagePageResponse;
import com.peachfive.peachtalk.chat.entity.Conversation;
import com.peachfive.peachtalk.chat.entity.Message;
import com.peachfive.peachtalk.chat.entity.MessageStatus;
import com.peachfive.peachtalk.chat.repository.ConversationRepository;
import com.peachfive.peachtalk.chat.repository.MessageRepository;
import com.peachfive.peachtalk.common.exception.BusinessException;
import com.peachfive.peachtalk.common.exception.ErrorCode;
import java.util.ArrayList;
import java.util.List;
import org.springframework.data.domain.Limit;
import org.springframework.stereotype.Service;

/**
 * 대화 이력 조회. 대화방은 로그인 회원 × 캐릭터로 찾으므로 다른 회원의 대화방은 조회되지 않는다.
 * 차단된 메시지는 이력에서 뺀다 (앱은 전송 시 MESSAGE_BLOCKED를 받아 말풍선을 지우고 팝업으로 안내).
 */
@Service
public class ChatHistoryService {

    private static final int DEFAULT_LIMIT = 20;
    private static final int MAX_LIMIT = 50;
    private static final int DEFAULT_CONTEXT_LIMIT = 10;   // context: 고른 메시지 앞뒤로 각각 몇 개

    private final CharacterRepository characterRepository;
    private final ConversationRepository conversationRepository;
    private final MessageRepository messageRepository;
    private final ChatMessageAssembler chatMessageAssembler;

    public ChatHistoryService(CharacterRepository characterRepository,
                              ConversationRepository conversationRepository,
                              MessageRepository messageRepository,
                              ChatMessageAssembler chatMessageAssembler) {
        this.characterRepository = characterRepository;
        this.conversationRepository = conversationRepository;
        this.messageRepository = messageRepository;
        this.chatMessageAssembler = chatMessageAssembler;
    }

    // cursor가 없으면 최신 메시지부터, 있으면 그 ID보다 오래된 메시지부터 limit개
    // after가 있으면 그 ID보다 최신 메시지를 오래된 순으로 limit개 (context의 nextCursor로 이어 불러오기)
    public MessagePageResponse getMessages(Long memberId, Long characterId, Long cursor, Long after, Integer limit) {
        if (cursor != null && after != null) {
            throw new BusinessException(ErrorCode.INVALID_REQUEST);   // 방향이 반대라 둘 중 하나만 받는다
        }
        if (!characterRepository.existsById(characterId)) {
            throw new BusinessException(ErrorCode.NOT_FOUND);
        }
        int size = limit == null ? DEFAULT_LIMIT : Math.clamp(limit, 1, MAX_LIMIT);
        // 앱쪽에서 limit을 보내줄 수도 있는데, 이상한 값을 줘도 서버에서 막을 수 있는 안전 장치
        // Math.clamp(값, 최소, 최대): 값이 최소~최대 범위를 벗어나면 가장 가까운 경계값으로 맞춰주는 메서드

        // 아직 대화방을 연 적이 없으면 빈 이력 (조회만 하고 대화방을 만들지 않는다)
        return conversationRepository.findByMemberIdAndCharacterId(memberId, characterId)
                .map(conversation -> after == null
                        ? toPage(conversation.getId(), characterId, cursor, size)
                        : toNewerPage(conversation.getId(), characterId, after, size))
                .orElse(new MessagePageResponse(List.of(), null));
    }

    // 검색 결과 하나를 골랐을 때: 그 메시지와 앞뒤로 limit개씩을 오래된 순으로
    public ChatContextResponse getContext(Long memberId, Long characterId, Long messageId, Integer limit) {
        int size = limit == null ? DEFAULT_CONTEXT_LIMIT : Math.clamp(limit, 1, MAX_LIMIT);
        Conversation conversation = conversationRepository.findByMemberIdAndCharacterId(memberId, characterId)
                .orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND));
        // 내 대화방의 정상 메시지만 고를 수 있다 (남의 메시지·차단된 메시지는 없는 것처럼 404)
        Message target = messageRepository.findById(messageId)
                .filter(message -> message.getConversationId().equals(conversation.getId()))
                .filter(message -> message.getStatus() == MessageStatus.NORMAL)
                .orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND));

        // 앞뒤 모두 한 개 더 가져와서, 남는 게 있으면 그쪽에 메시지가 더 있다는 뜻 (이력 조회와 같은 방식)
        List<Message> olderNewestFirst = messageRepository.findByConversationIdAndStatusAndIdLessThanOrderByIdDesc(
                conversation.getId(), MessageStatus.NORMAL, target.getId(), Limit.of(size + 1));
        List<Message> newerOldestFirst = messageRepository.findByConversationIdAndStatusAndIdGreaterThanOrderByIdAsc(
                conversation.getId(), MessageStatus.NORMAL, target.getId(), Limit.of(size + 1));
        boolean hasOlder = olderNewestFirst.size() > size;
        boolean hasNewer = newerOldestFirst.size() > size;

        List<Message> messages = new ArrayList<>();
        messages.addAll((hasOlder ? olderNewestFirst.subList(0, size) : olderNewestFirst).reversed());
        messages.add(target);
        messages.addAll(hasNewer ? newerOldestFirst.subList(0, size) : newerOldestFirst);

        List<ChatMessageResponse> items = chatMessageAssembler.toResponses(messages, characterId);
        String previousCursor = hasOlder ? items.getFirst().id() : null;   // 이력 조회의 cursor로
        String nextCursor = hasNewer ? items.getLast().id() : null;        // 이력 조회의 after로
        return new ChatContextResponse(items, previousCursor, nextCursor);
    }

    private MessagePageResponse toPage(Long conversationId, Long characterId, Long cursor, int size) {
        // 한 개 더 가져와서, 남는 게 있으면 더 오래된 페이지가 있다는 뜻
        List<Message> newestFirst = messageRepository.findByConversationIdAndStatusAndIdLessThanOrderByIdDesc(
                conversationId, MessageStatus.NORMAL, cursor == null ? Long.MAX_VALUE : cursor,
                Limit.of(size + 1)); // cursor는 최초에는 null -> MAX_VALUE
        boolean hasMore = newestFirst.size() > size; // limit 보다 더 많이 가져왔다 -> 메시지가 더 있다 (DB에 COUNT 집계 안 하기 위해서 이렇게)
        List<Message> page = hasMore ? newestFirst.subList(0, size) : newestFirst;

        List<ChatMessageResponse> items = chatMessageAssembler.toResponses(page.reversed(), characterId);   // 오래된 순으로 뒤집기
        String nextCursor = hasMore ? items.getFirst().id() : null;   // nextCursor가 null이 되면 더 읽을 메시지가 없음
        return new MessagePageResponse(items, nextCursor);
    }

    // after보다 최신 메시지 limit개. 이미 오래된 순으로 가져오므로 뒤집지 않는다
    // nextCursor는 다음 요청의 after로 넘길 값 (마지막 = 가장 최신 메시지)
    private MessagePageResponse toNewerPage(Long conversationId, Long characterId, Long after, int size) {
        List<Message> oldestFirst = messageRepository.findByConversationIdAndStatusAndIdGreaterThanOrderByIdAsc(
                conversationId, MessageStatus.NORMAL, after, Limit.of(size + 1));
        boolean hasMore = oldestFirst.size() > size;
        List<Message> page = hasMore ? oldestFirst.subList(0, size) : oldestFirst;

        List<ChatMessageResponse> items = chatMessageAssembler.toResponses(page, characterId);
        String nextCursor = hasMore ? items.getLast().id() : null;
        return new MessagePageResponse(items, nextCursor);
    }
}
