package com.peachfive.peachtalk.chat.dto;

import com.peachfive.peachtalk.character.entity.Character;
import com.peachfive.peachtalk.character.entity.CharacterGroup;
import com.peachfive.peachtalk.chat.entity.Message;
import com.peachfive.peachtalk.chat.entity.MessageRole;
import com.peachfive.peachtalk.user.entity.Member;
import java.time.OffsetDateTime;
import java.util.List;

/**
 * FastAPI POST /chat 요청 본문 (S15P31C109-118 계약, JSON은 camelCase).
 * history는 현재 메시지를 빼고 차단 메시지도 뺀 최근 대화를 오래된 순으로 담는다.
 * Message·Persona는 배치의 선제발화 요청(POST /proactive, S15P31C109-279)도 같이 쓰므로 common에 둔다.
 */
public record AiChatRequest(
        Long userId,
        Long characterId,
        AiMessage message,
        List<AiMessage> history,
        Persona persona
) {
    public record AiMessage(Long id, String role, String text, OffsetDateTime createdAt) {
        // 계약의 role은 소문자 user / assistant
        public static AiMessage from(Message message) {
            String role = message.getRole() == MessageRole.USER ? "user" : "assistant";
            return new AiMessage(message.getId(), role, message.getText(), message.getCreatedAt());
        }
    }

    // profile = 그룹 배경(context) + 캐릭터 persona_profile + 대화 상대(사용자 닉네임) 단락
    public record Persona(String name, String profile, Integer version) {
        // FastAPI는 profile을 프롬프트에 그대로 넣으므로, 계약(118)을 바꾸지 않고 사용자 정보를 단락으로 붙인다 (272).
        // api 채팅과 batch 선제발화가 같은 조립을 쓴다
        public static Persona of(CharacterGroup group, Character character, Member member) {
            String profile = group.getContext() + "\n\n" + character.getPersonaProfile()
                    + "\n\n[대화 상대]\n닉네임: " + member.getNickname();
            return new Persona(character.getName(), profile, character.getPersonaVersion());
        }
    }
}
