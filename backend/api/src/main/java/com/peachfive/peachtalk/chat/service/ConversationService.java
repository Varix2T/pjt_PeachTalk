package com.peachfive.peachtalk.chat.service;

import com.peachfive.peachtalk.character.entity.Character;
import com.peachfive.peachtalk.chat.entity.Conversation;
import com.peachfive.peachtalk.chat.entity.Message;
import com.peachfive.peachtalk.chat.entity.MessageRole;
import com.peachfive.peachtalk.chat.repository.ConversationRepository;
import com.peachfive.peachtalk.chat.repository.MessageRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 대화방 열기. 대화방을 만드는 곳은 이 클래스 하나뿐이다.
 * 새로 만들 때는 캐릭터의 최초 메시지를 ASSISTANT 메시지로 함께 저장해, 모든 대화방이 최초 메시지로 시작하게 한다.
 */
@Service
public class ConversationService {

    private final ConversationRepository conversationRepository;
    private final MessageRepository messageRepository;

    public ConversationService(ConversationRepository conversationRepository,
                               MessageRepository messageRepository) {
        this.conversationRepository = conversationRepository;
        this.messageRepository = messageRepository;
    }

    // 이미 있으면 그대로 돌려주므로 여러 번 불러도 대화방·최초 메시지가 늘어나지 않는다
    @Transactional
    public Conversation open(Long memberId, Character character) {
        return conversationRepository.findByMemberIdAndCharacterId(memberId, character.getId())
                .orElseGet(() -> create(memberId, character));
    }

    private Conversation create(Long memberId, Character character) {
        Conversation conversation = conversationRepository.save(new Conversation(memberId, character.getId()));
        messageRepository.save(new Message(conversation.getId(), MessageRole.ASSISTANT, character.getInitialMessage()));
        return conversation;
    }
}
