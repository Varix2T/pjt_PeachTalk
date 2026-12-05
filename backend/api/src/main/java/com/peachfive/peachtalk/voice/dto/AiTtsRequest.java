package com.peachfive.peachtalk.voice.dto;

/**
 * FastAPI POST /tts 요청 본문 (S15P31C109-314 계약, camelCase).
 * 본문·감정·음성 ID는 Spring이 DB(저장된 답변, characters.voice_id)에서 읽어 담는다. FastAPI는 public 스키마를 읽지 않는다.
 *
 * @param text    저장된 답변 본문. FastAPI는 1~1000자만 받으므로 넘는 답변은 Spring이 보내지 않는다 (VOICE_NOT_SUPPORTED)
 * @param emotion 같은 답변의 감정 (neutral·happy·shy·worried·surprised). null이면 기본 말투
 * @param voiceId 캐릭터 음성 ID (예: niah_voice)
 */
public record AiTtsRequest(
        Long userId,
        Long characterId,
        Long messageId,
        String text,
        String emotion,
        String voiceId
) {
}
