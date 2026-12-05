package com.peachfive.peachtalk.user.dto;

// 알림 설정 수정 요청 (PATCH /api/members/me/notification-settings, application/json. S15P31C109-280)
// 보낸 값만 바꾼다. 둘 다 없으면 400 VALIDATION_FAILED
public record UpdateNotificationSettingsRequest(Boolean pushEnabled, Boolean proactiveEnabled) {

    public boolean isEmpty() {
        return pushEnabled == null && proactiveEnabled == null;
    }
}
