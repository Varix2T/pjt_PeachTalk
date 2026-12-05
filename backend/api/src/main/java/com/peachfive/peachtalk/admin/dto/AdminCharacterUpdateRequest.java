package com.peachfive.peachtalk.admin.dto;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

// 관리자 캐릭터 수정 요청 (PATCH /api/admin/characters/{id}, application/json. S15P31C109-339)
// 보낸 값만 바꾼다 (null = 그대로). 길이 제한은 DB 컬럼(V4·V5·V17)과 맞춘다
// - 필수 항목(이름·소개·첫 인사·색·페르소나)은 보낼 거면 내용이 있어야 한다 (빈 문자열·공백만 있으면 400)
// - 선택 항목(channelPreviewText·voiceId)은 빈 문자열을 보내면 지운다
// - 선제발화 간격의 "최대 >= 최소"는 저장된 값과 합쳐 봐야 해서 AdminCharacterService가 확인한다
// code·groupId·profileImageUrl은 여기서 고치지 않는다
public record AdminCharacterUpdateRequest(
        @Size(max = 100, message = "이름은 100자 이하로 입력해 주세요.")
        @Pattern(regexp = HAS_TEXT, message = "이름을 입력해 주세요.")
        String name,

        @Size(max = 100, message = "영문 이름은 100자 이하로 입력해 주세요.")
        @Pattern(regexp = HAS_TEXT, message = "영문 이름을 입력해 주세요.")
        String nameEn,

        @Size(max = 200, message = "한 줄 소개는 200자 이하로 입력해 주세요.")
        @Pattern(regexp = HAS_TEXT, message = "한 줄 소개를 입력해 주세요.")
        String shortBio,

        @Pattern(regexp = HAS_TEXT, message = "상세 소개를 입력해 주세요.")
        String bio,

        @Pattern(regexp = HAS_TEXT, message = "첫 인사를 입력해 주세요.")
        String initialMessage,

        @Size(max = 100, message = "프로필 말풍선 문구는 100자 이하로 입력해 주세요.")
        String channelPreviewText,

        @Pattern(regexp = COLOR, message = "대표 색은 #RRGGBB 형식으로 입력해 주세요.")
        String themeColor,

        @Pattern(regexp = COLOR, message = "아바타 배경 색은 #RRGGBB 형식으로 입력해 주세요.")
        String avatarBgColor,

        @Pattern(regexp = HAS_TEXT, message = "페르소나를 입력해 주세요.")
        String personaProfile,

        @Size(max = 50, message = "음성 ID는 50자 이하로 입력해 주세요.")
        String voiceId,

        @Min(value = 1, message = "선제발화 최소 간격은 1시간 이상이어야 합니다.")
        Integer proactiveMinHours,

        @Min(value = 1, message = "선제발화 최대 간격은 1시간 이상이어야 합니다.")
        Integer proactiveMaxHours) {

    // 공백이 아닌 글자가 하나라도 있어야 한다. (?s)는 줄바꿈이 섞인 긴 본문에도 맞게 한다
    // @NotBlank는 null도 막아서 "보낸 값만 바꾼다"에 쓸 수 없다. @Pattern은 null이면 검사하지 않는다
    private static final String HAS_TEXT = "(?s).*\\S.*";
    private static final String COLOR = "^#[0-9A-Fa-f]{6}$";
}
