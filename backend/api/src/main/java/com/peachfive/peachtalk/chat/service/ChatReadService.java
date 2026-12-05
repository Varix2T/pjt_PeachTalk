package com.peachfive.peachtalk.chat.service;

import com.peachfive.peachtalk.character.repository.CharacterRepository;
import com.peachfive.peachtalk.chat.dto.ReadResponse;
import com.peachfive.peachtalk.chat.entity.Conversation;
import com.peachfive.peachtalk.chat.entity.MessageRole;
import com.peachfive.peachtalk.chat.entity.MessageStatus;
import com.peachfive.peachtalk.chat.repository.ConversationRepository;
import com.peachfive.peachtalk.chat.repository.MessageRepository;
import com.peachfive.peachtalk.common.exception.BusinessException;
import com.peachfive.peachtalk.common.exception.ErrorCode;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 읽음 처리. 대화방마다 마지막으로 읽은 메시지 ID 하나만 저장하고, 안 읽은 수는 그때그때 센다.
 * 안 읽은 수는 캐릭터(ASSISTANT)가 보낸 정상 메시지만 센다. 내가 보낸 메시지는 넣지 않는다.
 */
@Service
public class ChatReadService {

    private final CharacterRepository characterRepository;
    private final ConversationRepository conversationRepository;
    private final MessageRepository messageRepository;

    public ChatReadService(CharacterRepository characterRepository,
                           ConversationRepository conversationRepository,
                           MessageRepository messageRepository) {
        this.characterRepository = characterRepository;
        this.conversationRepository = conversationRepository;
        this.messageRepository = messageRepository;
    }

    @Transactional
    public ReadResponse markRead(Long memberId, Long characterId, Long lastReadMessageId) {
        if (!characterRepository.existsById(characterId)) {
            throw new BusinessException(ErrorCode.NOT_FOUND);
        }
        Conversation conversation = conversationRepository.findByMemberIdAndCharacterId(memberId, characterId)
                .orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND));
        // 이 대화방의 메시지가 아니면 거부 (다른 대화방 ID로 읽음 위치를 옮기지 못하게)
        if (!messageRepository.existsByIdAndConversationId(lastReadMessageId, conversation.getId())) {
            throw new BusinessException(ErrorCode.NOT_FOUND);
        }
        conversation.markReadUpTo(lastReadMessageId);   // 트랜잭션이 끝날 때 바뀐 값이 저장된다 (JPA의 변경감지)
        return new ReadResponse(countUnread(conversation));
    }

    // AI에게 메시지를 보내면 사용자는 그 대화방 안에 있으므로 conversations 테이블의 last_read_message_id를 맨 뒤로 옮긴다
    @Transactional
    public void markReadUpTo(Long conversationId, Long messageId) {
        conversationRepository.findById(conversationId)
                .ifPresent(conversation -> conversation.markReadUpTo(messageId)); // Conversation의 markReadUpTo가 last_read_message_id를 뒤로 옮김
    }

    // 안 읽은 메시지는 전부 AI의 메시지니까 last_read_message_id 뒤에 AI 메시지가 몇 개인지 센다
    public long countUnread(Conversation conversation) {
        Long lastRead = conversation.getLastReadMessageId();
        return messageRepository.countByConversationIdAndRoleAndStatusAndIdGreaterThan(
                conversation.getId(), MessageRole.ASSISTANT, MessageStatus.NORMAL,
                lastRead == null ? 0L : lastRead);   // 한 번도 안 읽었으면 전부
    }
}
