package com.peachfive.peachtalk.voice.service;

import com.peachfive.peachtalk.voice.dto.VoiceStateResponse;
import com.peachfive.peachtalk.voice.entity.MessageVoice;
import com.peachfive.peachtalk.voice.entity.VoiceStatus;
import com.peachfive.peachtalk.voice.repository.MessageVoiceRepository;
import java.time.Clock;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.Collection;
import java.util.HashMap;
import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * 답변 음성 상태를 앱에 보여 줄 값(none / generating / ready / failed)으로 바꾼다 (S15P31C109-315·328).
 * 음성 API(VOICE-1·2)와 채팅 메시지 응답(voiceState)이 같은 규칙을 쓰도록 여기 한 곳에 둔다.
 *
 *   행 없음                          → none (요청한 적 없음)
 *   READY                           → ready
 *   FAILED, 기준 시간 넘긴 GENERATING → failed (서버 재시작 등으로 멈춤. 다시 요청하면 재시도)
 *   기준 시간 안의 GENERATING         → generating
 */
@Component
public class VoiceStateReader {

    private final MessageVoiceRepository messageVoiceRepository;
    private final Clock clock;
    private final Duration generatingTimeout;

    public VoiceStateReader(MessageVoiceRepository messageVoiceRepository,
                            Clock clock,
                            @Value("${peachtalk.voice.generating-timeout}") Duration generatingTimeout) {
        this.messageVoiceRepository = messageVoiceRepository;
        this.clock = clock;
        this.generatingTimeout = generatingTimeout;
    }

    /**
     * 메시지 여러 개의 음성 상태를 한 번에 읽는다 (채팅 목록·검색용. 메시지마다 따로 조회하지 않는다).
     * 넘긴 ID는 모두 결과에 들어가고, 음성을 요청한 적 없는 메시지는 none이다.
     * 사용자 메시지인지는 보지 않는다 (사용자 메시지에는 음성 행이 생기지 않으므로 none). 부르는 쪽이 AI 답변 ID만 넘기면 된다
     */
    public Map<Long, String> statesOf(Collection<Long> messageIds) {
        Map<Long, String> states = new HashMap<>();
        if (messageIds.isEmpty()) {
            return states;
        }
        messageIds.forEach(id -> states.put(id, VoiceStateResponse.NONE));
        OffsetDateTime staleBefore = staleBefore();
        for (MessageVoice voice : messageVoiceRepository.findAllById(messageIds)) {
            states.put(voice.getMessageId(), stateOf(voice, staleBefore));
        }
        return states;
    }

    // 행 하나의 상태 (행이 있을 때)
    public String stateOf(MessageVoice voice) {
        return stateOf(voice, staleBefore());
    }

    // 이 시각보다 먼저 요청된 GENERATING은 멈춘 것으로 본다
    public OffsetDateTime staleBefore() {
        return OffsetDateTime.now(clock).minus(generatingTimeout);
    }

    private static String stateOf(MessageVoice voice, OffsetDateTime staleBefore) {
        if (voice.getStatus() == VoiceStatus.READY) {
            return VoiceStateResponse.READY;
        }
        if (voice.getStatus() == VoiceStatus.FAILED || voice.isStale(staleBefore)) {
            return VoiceStateResponse.FAILED;
        }
        return VoiceStateResponse.GENERATING;
    }
}
