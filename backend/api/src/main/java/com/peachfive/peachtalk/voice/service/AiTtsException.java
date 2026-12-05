package com.peachfive.peachtalk.voice.service;

/**
 * 음성 합성 실패 (S15P31C109-315). 앱에 바로 보이는 오류가 아니다.
 * 합성은 백그라운드에서 돌기 때문에, 받는 쪽이 음성을 FAILED로 바꾸고 차감을 환불한 뒤 reason을 로그로 남긴다.
 *
 * reason: FastAPI가 준 오류 코드(VOICE_NOT_CONFIGURED·TTS_TIMEOUT·TTS_UPSTREAM_ERROR·TTS_UNAVAILABLE·VALIDATION_ERROR)
 *         또는 Spring 쪽 원인(TIMEOUT: 기다리다 포기, CONNECTION_FAILED: 연결·전송 실패, INVALID_RESPONSE: 응답 형식이 틀림)
 */
public class AiTtsException extends RuntimeException {

    public static final String TIMEOUT = "TIMEOUT";
    public static final String CONNECTION_FAILED = "CONNECTION_FAILED";
    public static final String INVALID_RESPONSE = "INVALID_RESPONSE";

    private final String reason;

    public AiTtsException(String reason, String message) {
        super(message);
        this.reason = reason;
    }

    public AiTtsException(String reason, String message, Throwable cause) {
        super(message, cause);
        this.reason = reason;
    }

    public String getReason() {
        return reason;
    }
}
