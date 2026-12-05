package com.peachfive.peachtalk.chat.service;

import com.peachfive.peachtalk.chat.dto.ChatMessageResponse;
import com.peachfive.peachtalk.chat.dto.ChatMessageResponse.Event;
import com.peachfive.peachtalk.chat.dto.ChatMessageResponse.EventLink;
import com.peachfive.peachtalk.chat.entity.Message;
import com.peachfive.peachtalk.chat.entity.MessageRole;
import com.peachfive.peachtalk.event.entity.CharacterEvent;
import com.peachfive.peachtalk.event.repository.CharacterEventRepository;
import com.peachfive.peachtalk.voice.dto.VoiceStateResponse;
import com.peachfive.peachtalk.voice.service.VoiceStateReader;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.springframework.stereotype.Component;

/**
 * 메시지 묶음을 앱 응답으로 바꾼다. AI 답변의 음성 상태(voiceState, S15P31C109-328)와
 * 캐릭터 이벤트 공지 정보(event, S15P31C109-418)를 함께 채운다.
 * 메시지마다 따로 조회하지 않고, 묶음 안의 ID를 모아 한 번에 읽는다.
 * 사용자 메시지는 음성이 없으므로 조회하지 않고 none이다.
 */
@Component
public class ChatMessageAssembler {

    // 이벤트 행을 못 찾을 때(외래키라 실제로는 없다)도 공지 표시는 유지한다
    private static final Event EVENT_WITHOUT_LINK = new Event(null);

    private final VoiceStateReader voiceStateReader;
    private final CharacterEventRepository characterEventRepository;

    public ChatMessageAssembler(VoiceStateReader voiceStateReader, CharacterEventRepository characterEventRepository) {
        this.voiceStateReader = voiceStateReader;
        this.characterEventRepository = characterEventRepository;
    }

    /** 묶음 안 메시지들의 음성 상태(메시지 ID → 상태)와 이벤트 정보(이벤트 ID → 공지 정보) */
    public record Extras(Map<Long, String> voiceStates, Map<Long, Event> events) {
    }

    // 한 대화방(캐릭터 하나)의 메시지 묶음. 순서는 넘긴 그대로
    public List<ChatMessageResponse> toResponses(List<Message> messages, Long characterId) {
        Extras extras = extrasOf(messages);
        return messages.stream()
                .map(message -> toResponse(message, characterId, extras))
                .toList();
    }

    // 여러 대화방에 걸친 묶음(대화 목록의 마지막 메시지들)은 먼저 한 번에 읽고 toResponse로 하나씩 만든다
    public Extras extrasOf(Collection<Message> messages) {
        List<Long> answerIds = messages.stream()
                .filter(message -> message.getRole() == MessageRole.ASSISTANT)
                .map(Message::getId)
                .toList();
        return new Extras(voiceStateReader.statesOf(answerIds), eventsOf(messages));
    }

    public ChatMessageResponse toResponse(Message message, Long characterId, Extras extras) {
        Event event = message.getCharacterEventId() == null
                ? null
                : extras.events().getOrDefault(message.getCharacterEventId(), EVENT_WITHOUT_LINK);
        return ChatMessageResponse.from(message, characterId,
                extras.voiceStates().getOrDefault(message.getId(), VoiceStateResponse.NONE), event);
    }

    // 이벤트 메시지가 하나도 없으면 조회하지 않는다
    private Map<Long, Event> eventsOf(Collection<Message> messages) {
        List<Long> eventIds = messages.stream()
                .map(Message::getCharacterEventId)
                .filter(Objects::nonNull)
                .distinct()
                .toList();
        Map<Long, Event> events = new HashMap<>();
        if (eventIds.isEmpty()) {
            return events;
        }
        for (CharacterEvent event : characterEventRepository.findAllById(eventIds)) {
            EventLink link = event.getLinkUrl() == null ? null : new EventLink(event.getLinkUrl(), event.getLinkLabel());
            events.put(event.getId(), new Event(link));
        }
        return events;
    }
}
