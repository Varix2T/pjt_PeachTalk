package com.peachfive.peachtalk.user.service;

import com.peachfive.peachtalk.common.exception.BusinessException;
import com.peachfive.peachtalk.common.exception.ErrorCode;
import com.peachfive.peachtalk.user.dto.NotificationSettingsResponse;
import com.peachfive.peachtalk.user.dto.RegisterPushTokenRequest;
import com.peachfive.peachtalk.user.dto.UpdateNotificationSettingsRequest;
import com.peachfive.peachtalk.user.entity.Member;
import com.peachfive.peachtalk.user.entity.PushToken;
import com.peachfive.peachtalk.user.repository.PushTokenRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

// 기기 토큰 등록·삭제와 알림 설정 (S15P31C109-280, 설계: backend/docs/proactive-message.md 10절)
// 푸시를 보내는 쪽은 배치 서버(ProactivePushService)다. 여기서는 토큰과 설정만 관리한다
@Service
public class MemberNotificationService {

    private final PushTokenRepository pushTokenRepository;
    private final MemberAccessService memberAccessService;

    public MemberNotificationService(PushTokenRepository pushTokenRepository,
                                     MemberAccessService memberAccessService) {
        this.pushTokenRepository = pushTokenRepository;
        this.memberAccessService = memberAccessService;
    }

    // 기기 토큰 등록. 같은 토큰이 이미 있으면 현재 회원으로 옮긴다 (upsert)
    // - 재로그인: 같은 회원이면 플랫폼·갱신 시각만 바뀐다
    // - 기기 공유: 다른 회원이 로그인했으면 그 회원 것이 되고, 이전 회원에게는 더 이상 가지 않는다
    @Transactional
    public void registerPushToken(Long memberId, RegisterPushTokenRequest request) {
        memberAccessService.checkUsable(memberId);
        pushTokenRepository.findByToken(request.token()).ifPresentOrElse(
                existing -> existing.reassign(memberId, request.platform()),
                () -> pushTokenRepository.save(new PushToken(memberId, request.token(), request.platform())));
    }

    // 기기 토큰 삭제 (앱이 로그아웃할 때 호출). 없어도, 다른 회원 것이어도 조용히 204
    // 탈퇴·이용 제한 회원도 지울 수 있다 (정리 작업이라 막을 이유가 없다)
    @Transactional
    public void deletePushToken(Long memberId, String token) {
        pushTokenRepository.findByToken(token)
                .filter(found -> found.getMemberId().equals(memberId))
                .ifPresent(pushTokenRepository::delete);
    }

    @Transactional(readOnly = true)
    public NotificationSettingsResponse getSettings(Long memberId) {
        return NotificationSettingsResponse.from(memberAccessService.getUsableMember(memberId));
    }

    // 보낸 값만 바꾼다. 둘 다 없으면 400
    @Transactional
    public NotificationSettingsResponse updateSettings(Long memberId, UpdateNotificationSettingsRequest request) {
        if (request.isEmpty()) {
            throw new BusinessException(ErrorCode.VALIDATION_FAILED, "바꿀 알림 설정을 하나 이상 보내 주세요.");
        }
        Member member = memberAccessService.getUsableMember(memberId);
        member.changeNotificationSettings(request.pushEnabled(), request.proactiveEnabled());
        return NotificationSettingsResponse.from(member);
    }
}
