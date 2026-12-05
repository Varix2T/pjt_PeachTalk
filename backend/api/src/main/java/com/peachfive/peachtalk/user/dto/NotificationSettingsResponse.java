package com.peachfive.peachtalk.user.dto;

import com.peachfive.peachtalk.user.entity.Member;

// 알림 설정 응답 (GET·PATCH /api/members/me/notification-settings. S15P31C109-280)
// pushEnabled: "새 메시지 수신 알림" (끄면 푸시만 안 감), proactiveEnabled: "캐릭터 선제 발화 알림" (끄면 선제발화 자체를 안 만듦)
public record NotificationSettingsResponse(boolean pushEnabled, boolean proactiveEnabled) {

    public static NotificationSettingsResponse from(Member member) {
        return new NotificationSettingsResponse(member.isPushEnabled(), member.isProactiveEnabled());
    }
}
