package com.peachfive.peachtalk.user.dto;

// FastAPI POST /guardrail/input 요청. 검사할 문장만 보낸다 (FastAPI는 다른 필드가 있으면 422)
public record AiGuardrailRequest(String text) {
}
