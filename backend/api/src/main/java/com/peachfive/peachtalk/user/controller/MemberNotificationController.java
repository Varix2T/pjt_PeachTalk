package com.peachfive.peachtalk.user.controller;

import com.peachfive.peachtalk.common.security.LoginMember;
import com.peachfive.peachtalk.user.dto.NotificationSettingsResponse;
import com.peachfive.peachtalk.user.dto.RegisterPushTokenRequest;
import com.peachfive.peachtalk.user.dto.UpdateNotificationSettingsRequest;
import com.peachfive.peachtalk.user.service.MemberNotificationService;
import jakarta.validation.Valid;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

// /api/members/me/push-tokens, /api/members/me/notification-settings (S15P31C109-280). 모두 로그인 필요
// 앱은 FCM 토큰을 받을 때마다 등록하고, 로그아웃 때 삭제한다. 탈퇴 때는 서버가 그 회원의 토큰을 모두 지운다
@RestController
@RequestMapping("/members/me")
public class MemberNotificationController {

    private final MemberNotificationService notificationService;

    public MemberNotificationController(MemberNotificationService notificationService) {
        this.notificationService = notificationService;
    }

    // 기기 토큰 등록 (같은 토큰이면 현재 회원으로 옮김). 성공하면 204
    @PostMapping("/push-tokens")
    public ResponseEntity<Void> registerPushToken(@AuthenticationPrincipal LoginMember loginMember,
                                                  @Valid @RequestBody RegisterPushTokenRequest request) {
        notificationService.registerPushToken(loginMember.memberId(), request);
        return ResponseEntity.noContent().build();
    }

    // 기기 토큰 삭제. 없어도 204
    @DeleteMapping("/push-tokens/{token}")
    public ResponseEntity<Void> deletePushToken(@AuthenticationPrincipal LoginMember loginMember,
                                                @PathVariable String token) {
        notificationService.deletePushToken(loginMember.memberId(), token);
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/notification-settings")
    public ResponseEntity<NotificationSettingsResponse> getNotificationSettings(
            @AuthenticationPrincipal LoginMember loginMember) {
        return ResponseEntity.ok(notificationService.getSettings(loginMember.memberId()));
    }

    // 보낸 값만 바꾼다. 둘 다 없으면 400 VALIDATION_FAILED
    @PatchMapping("/notification-settings")
    public ResponseEntity<NotificationSettingsResponse> updateNotificationSettings(
            @AuthenticationPrincipal LoginMember loginMember,
            @RequestBody UpdateNotificationSettingsRequest request) {
        return ResponseEntity.ok(notificationService.updateSettings(loginMember.memberId(), request));
    }
}
