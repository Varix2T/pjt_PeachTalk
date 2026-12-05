package com.peachfive.peachtalk.user.dto;

import com.peachfive.peachtalk.user.entity.PushPlatform;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

// 기기 토큰 등록 요청 (POST /api/members/me/push-tokens, application/json. S15P31C109-280)
// 앱이 FCM에서 토큰을 받을 때마다(설치·로그인·토큰 갱신) 보낸다. 같은 토큰이면 현재 회원으로 옮긴다
public record RegisterPushTokenRequest(
        // FCM 등록 토큰. DB 컬럼 push_tokens.token VARCHAR(512)와 맞춘다
        @NotBlank(message = "기기 토큰을 입력해 주세요.")
        @Size(max = 512, message = "기기 토큰이 너무 깁니다.")
        String token,

        // ANDROID / IOS. 다른 값이면 400 INVALID_REQUEST
        @NotNull(message = "플랫폼을 입력해 주세요.")
        PushPlatform platform) {

    // 로그에 토큰 전체가 남지 않게 한다 (토큰이 있으면 그 기기로 푸시를 보낼 수 있다)
    @Override
    public String toString() {
        return "RegisterPushTokenRequest[token=****, platform=" + platform + "]";
    }
}
