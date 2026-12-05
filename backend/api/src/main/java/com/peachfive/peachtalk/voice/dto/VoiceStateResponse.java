package com.peachfive.peachtalk.voice.dto;

import com.fasterxml.jackson.annotation.JsonInclude;

/**
 * 답변 음성 상태 (Notion VOICE-1·VOICE-2, S15P31C109-315).
 * id는 채팅 메시지 응답처럼 문자열로 준다.
 *
 * @param voiceState   none(요청한 적 없음) / generating(합성 중) / ready(재생 가능) / failed(실패, 다시 요청하면 재시도)
 * @param retryAfterMs generating일 때만. 앱이 이 시간 뒤에 상태를 다시 물어본다
 */
public record VoiceStateResponse(
        String messageId,
        String voiceState,
        @JsonInclude(JsonInclude.Include.NON_NULL) Long retryAfterMs
) {

    public static final String NONE = "none";
    public static final String GENERATING = "generating";
    public static final String READY = "ready";
    public static final String FAILED = "failed";

    public static VoiceStateResponse of(Long messageId, String voiceState) {
        return new VoiceStateResponse(String.valueOf(messageId), voiceState, null);
    }

    public static VoiceStateResponse generating(Long messageId, long retryAfterMs) {
        return new VoiceStateResponse(String.valueOf(messageId), GENERATING, retryAfterMs);
    }
}
