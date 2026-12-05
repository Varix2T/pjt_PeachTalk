package com.peachfive.peachtalk.chat.repository;

import com.peachfive.peachtalk.chat.entity.Conversation;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;

public interface ConversationRepository extends JpaRepository<Conversation, Long> {

    // 회원 × 캐릭터 대화방은 하나뿐이다 (ux_conversations_member_character)
    Optional<Conversation> findByMemberIdAndCharacterId(Long memberId, Long characterId);

    List<Conversation> findByMemberId(Long memberId);
}
