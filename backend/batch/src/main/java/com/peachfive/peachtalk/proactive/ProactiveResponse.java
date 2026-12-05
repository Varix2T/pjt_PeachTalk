package com.peachfive.peachtalk.proactive;

/**
 * FastAPI POST /proactive 응답 본문 (S15P31C109-279).
 * result가 MESSAGE면 message, SKIP이면 reason, BLOCKED(출력 차단)면 blocked만 채워진다.
 */
public record ProactiveResponse(
        String result,
        Message message,
        String reason,
        Blocked blocked
) {
    public static final String MESSAGE = "MESSAGE";
    public static final String SKIP = "SKIP";
    public static final String BLOCKED = "BLOCKED";

    // 선제발화 본문. /chat의 answer와 같은 꼴
    public record Message(String text, String emotion) {
    }

    // /chat과 같은 차단 정보. 사용자 메시지가 없어 stage는 항상 OUTPUT
    public record Blocked(String stage, String code, String message) {
    }
}
