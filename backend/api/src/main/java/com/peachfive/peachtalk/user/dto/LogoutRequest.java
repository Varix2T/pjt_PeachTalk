package com.peachfive.peachtalk.user.dto;

import jakarta.validation.constraints.NotBlank;

// 로그아웃 요청 (Notion AUTH-4). 이 기기의 Refresh Token
public record LogoutRequest(
        @NotBlank(message = "필수값이 누락되었습니다.")
        String refreshToken) {
}
