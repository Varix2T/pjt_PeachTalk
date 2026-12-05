package com.peachfive.peachtalk.user.dto;

import com.peachfive.peachtalk.user.entity.Member;

// 로그인 응답의 member (Notion AUTH-2)
public record MemberSummaryResponse(
        Long memberId,
        String nickname,
        String profileImageUrl,
        String role,
        String planCode) {

    // 이미지 URL은 저장소 키를 바꾼 값 (MemberImageService.toUrl). 이미지가 없으면 null
    public static MemberSummaryResponse of(Member member, String planCode, String profileImageUrl) {
        return new MemberSummaryResponse(member.getId(), member.getNickname(), profileImageUrl,
                member.getRole().name(), planCode);
    }
}
