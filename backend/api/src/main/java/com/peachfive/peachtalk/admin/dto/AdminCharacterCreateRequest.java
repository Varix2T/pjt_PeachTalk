package com.peachfive.peachtalk.admin.dto;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

// 관리자 캐릭터 신규 등록 요청 (POST /api/admin/characters, application/json. S15P31C109-357)
// 길이 제한은 DB 컬럼(V4·V5·V17)과 맞춘다. 수정 요청(AdminCharacterUpdateRequest)과 달리 필수 값은 반드시 있어야 한다
// - 필수: groupId·code·name·nameEn·shortBio·bio·initialMessage·themeColor·avatarBgColor·personaProfile
// - 선택: channelPreviewText·voiceId (없거나 빈 문자열이면 NULL), proactiveMinHours·proactiveMaxHours (없으면 2·6시간)
// - code는 등록 뒤 바꿀 수 없다. 앱이 캐릭터별 이미지를 code로 고르기 때문이다
// 선제발화 간격의 "최대 >= 최소"와 그룹 존재·코드 중복은 AdminCharacterService가 확인한다. 프로필 이미지는 여기서 받지 않는다
public record AdminCharacterCreateRequest(
        @NotNull(message = "소속 그룹을 골라 주세요.")
        Long groupId,

        @NotBlank(message = "캐릭터 코드를 입력해 주세요.")
        @Size(max = 50, message = "캐릭터 코드는 50자 이하로 입력해 주세요.")
        @Pattern(regexp = CODE, message = "캐릭터 코드는 영문 소문자·숫자·하이픈(-)만 쓸 수 있습니다.")
        String code,

        @NotBlank(message = "이름을 입력해 주세요.")
        @Size(max = 100, message = "이름은 100자 이하로 입력해 주세요.")
        String name,

        @NotBlank(message = "영문 이름을 입력해 주세요.")
        @Size(max = 100, message = "영문 이름은 100자 이하로 입력해 주세요.")
        String nameEn,

        @NotBlank(message = "한 줄 소개를 입력해 주세요.")
        @Size(max = 200, message = "한 줄 소개는 200자 이하로 입력해 주세요.")
        String shortBio,

        @NotBlank(message = "상세 소개를 입력해 주세요.")
        String bio,

        @NotBlank(message = "첫 인사를 입력해 주세요.")
        String initialMessage,

        @Size(max = 100, message = "프로필 말풍선 문구는 100자 이하로 입력해 주세요.")
        String channelPreviewText,

        @NotBlank(message = "대표 색을 입력해 주세요.")
        @Pattern(regexp = COLOR, message = "대표 색은 #RRGGBB 형식으로 입력해 주세요.")
        String themeColor,

        @NotBlank(message = "아바타 배경 색을 입력해 주세요.")
        @Pattern(regexp = COLOR, message = "아바타 배경 색은 #RRGGBB 형식으로 입력해 주세요.")
        String avatarBgColor,

        @NotBlank(message = "페르소나를 입력해 주세요.")
        String personaProfile,

        @Size(max = 50, message = "음성 ID는 50자 이하로 입력해 주세요.")
        String voiceId,

        @Min(value = 1, message = "선제발화 최소 간격은 1시간 이상이어야 합니다.")
        Integer proactiveMinHours,

        @Min(value = 1, message = "선제발화 최대 간격은 1시간 이상이어야 합니다.")
        Integer proactiveMaxHours) {

    // 캐릭터·그룹 코드: 영문 소문자·숫자, 단어 사이에만 하이픈 (lumi, star-light). 사람이 읽는 식별자다
    static final String CODE = "^[a-z0-9]+(-[a-z0-9]+)*$";
    private static final String COLOR = "^#[0-9A-Fa-f]{6}$";
}
