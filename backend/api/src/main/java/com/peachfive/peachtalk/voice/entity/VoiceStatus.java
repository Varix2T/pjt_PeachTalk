package com.peachfive.peachtalk.voice.entity;

/** 답변 음성 상태. DB의 message_voices.status 값과 이름이 같다 */
public enum VoiceStatus {
    GENERATING,   // 합성 중 (FastAPI POST /tts 응답을 기다리는 중)
    READY,        // 재생 가능 (storage_key 있음)
    FAILED        // 실패. 다시 요청하면 재시도한다
}
