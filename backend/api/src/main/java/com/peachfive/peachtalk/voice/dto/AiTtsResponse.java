package com.peachfive.peachtalk.voice.dto;

/**
 * FastAPI POST /tts 성공 응답 (S15P31C109-314 계약).
 *
 * @param storageKey  비공개 S3 키 chat-audio/{characterId}/{messageId}.wav. 같은 답변을 다시 합성하면 같은 키에 덮어쓴다
 * @param contentType 항상 audio/wav
 */
public record AiTtsResponse(String storageKey, String contentType) {

    // 음성 파일 키는 이 접두사로만 저장한다 (DB 제약 ck_message_voices_key와 같음)
    public static final String KEY_PREFIX = "chat-audio/";
}
