package com.peachfive.peachtalk.user.dto;

import jakarta.validation.constraints.Size;

// 내 정보 수정 요청의 request 파트 (Notion AUTH-6, multipart/form-data)
// 모든 필드는 선택이다. 보내지 않거나 null이면 바꾸지 않는다
// 생일은 가입 때만 입력하고 수정할 수 없어서 필드가 없다. 앱이 보내도 무시된다
// 길이 제한은 회원가입(SignupRequest)·DB 컬럼(V1__create_member_tables.sql)과 맞춘다
public record UpdateMemberRequest(
        @Size(min = 2, max = 12, message = "닉네임은 2~12자로 입력해 주세요.")
        String nickname,

        // 빈 문자열("")이면 상태 메시지를 지운다
        @Size(max = 60, message = "상태 메시지는 60자 이하로 입력해 주세요.")
        String statusMessage,

        // true면 프로필·배경 사진을 지우고 기본 이미지로 되돌린다 (이미지 저장소를 붙일 때 처리)
        Boolean removeProfileImage,
        Boolean removeBackgroundImage) {
}
