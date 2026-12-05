package com.peachfive.peachtalk.user.dto;

// FastAPI POST /guardrail/input 응답
// 통과: {"blocked":false} / 차단: {"blocked":true,"reason":"판정 사유","message":"고정 공지"}
// reason·message는 앱에 보내지 않는다. 앱에는 NICKNAME_NOT_ALLOWED 문구만 간다
public record AiGuardrailResponse(Boolean blocked, String reason, String message) {
}
