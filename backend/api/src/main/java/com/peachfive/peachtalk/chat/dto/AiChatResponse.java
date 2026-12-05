package com.peachfive.peachtalk.chat.dto;

/**
 * FastAPI POST /chat 응답 본문 (S15P31C109-118 계약).
 * result가 ANSWER면 answer, BLOCKED면 blocked만 채워진다. usage는 아직 쓰지 않아 받지 않는다.
 */
public record AiChatResponse(
        String result,
        Answer answer,
        Blocked blocked
) {

    public static final String ANSWER = "ANSWER";
    public static final String BLOCKED = "BLOCKED";

    // emotion: 캐릭터 표정 (neutral / happy / shy / worried / surprised). S15P31C109-151에서 FastAPI가 채우기 시작했다
    public record Answer(String text, String emotion) {
    }

    // stage: INPUT(사용자 메시지 차단) / OUTPUT(AI 답변 차단)
    public record Blocked(String stage, String code, String message) {
    }
}
