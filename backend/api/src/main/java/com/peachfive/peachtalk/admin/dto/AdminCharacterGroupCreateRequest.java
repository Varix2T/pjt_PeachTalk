package com.peachfive.peachtalk.admin.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

// 관리자 캐릭터 그룹 등록 요청 (POST /api/admin/character-groups, S15P31C109-357)
// 솔로 캐릭터도 한 명짜리 그룹으로 등록한다. 다른 IP의 캐릭터는 그 IP의 그룹을 따로 만든다
// (그룹 배경이 AI 대화 때 캐릭터 설정 앞에 붙으므로, 다른 IP 캐릭터를 기존 그룹에 넣으면 배경이 섞인다)
public record AdminCharacterGroupCreateRequest(
        @NotBlank(message = "그룹 코드를 입력해 주세요.")
        @Size(max = 50, message = "그룹 코드는 50자 이하로 입력해 주세요.")
        @Pattern(regexp = AdminCharacterCreateRequest.CODE, message = "그룹 코드는 영문 소문자·숫자·하이픈(-)만 쓸 수 있습니다.")
        String code,

        @NotBlank(message = "그룹 이름을 입력해 주세요.")
        @Size(max = 100, message = "그룹 이름은 100자 이하로 입력해 주세요.")
        String name,

        @NotBlank(message = "그룹 배경 설정을 입력해 주세요.")
        String context) {
}
