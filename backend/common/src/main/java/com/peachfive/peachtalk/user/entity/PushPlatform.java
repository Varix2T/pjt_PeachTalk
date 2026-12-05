package com.peachfive.peachtalk.user.entity;

// 기기 토큰의 플랫폼 (push_tokens.platform). 지금은 FCM으로 둘 다 보내며, 플랫폼별 알림 옵션을 나눌 때 쓴다
public enum PushPlatform {
    ANDROID,
    IOS
}
