package com.peachfive.peachtalk.user.dto;

import jakarta.validation.constraints.NotBlank;

// 토큰 재발급 요청 (Notion AUTH-3)
public record ReissueRequest(
        @NotBlank(message = "필수값이 누락되었습니다.")
        String refreshToken) {
}
