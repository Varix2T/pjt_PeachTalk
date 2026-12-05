package com.peachfive.peachtalk.user.dto;

import com.peachfive.peachtalk.user.entity.Member;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;

// 회원 전체 정보 응답 (Notion AUTH-1 가입 응답의 member, AUTH-5 내 정보 조회)
public record MemberResponse(
        Long memberId,
        String email,
        String nickname,
        LocalDate birthday,
        String profileImageUrl,
        String backgroundImageUrl,
        String statusMessage,
        String role,
        String planCode,
        OffsetDateTime createdAt) {

    // 앱에는 한국 시간(+09:00)으로 보낸다. DB에는 UTC로 저장되어 있다
    private static final ZoneId KST = ZoneId.of("Asia/Seoul");

    // 이미지 URL은 저장소 키를 바꾼 값 (MemberImageService.toUrl). 이미지가 없으면 null
    public static MemberResponse of(Member member, String planCode,
                                    String profileImageUrl, String backgroundImageUrl) {
        return new MemberResponse(
                member.getId(),
                member.getEmail(),
                member.getNickname(),
                member.getBirthday(),
                profileImageUrl,
                backgroundImageUrl,
                member.getStatusMessage(),
                member.getRole().name(),
                planCode,
                member.getCreatedAt().atZoneSameInstant(KST).toOffsetDateTime());
    }
}
