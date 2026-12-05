package com.peachfive.peachtalk.admin.dto;

import com.peachfive.peachtalk.character.entity.Character;
import com.peachfive.peachtalk.character.entity.CharacterGroup;
import java.time.OffsetDateTime;
import java.util.List;

// 관리자 캐릭터 상세 (GET·PATCH /api/admin/characters/{id} 339, POST /api/admin/characters 357)
// 앱용 CharacterResponse와 달리 페르소나·음성 ID·선제발화 간격까지 내보낸다. 관리자 API에서만 쓴다
// groupId·groupName: 소속 그룹 (357). 등록할 때 정하고 그 뒤로는 바꾸지 않는다
// 사진 (360): profileImageUrl = 갤러리 1순위 사진 주소(앱과 같은 규칙, 없으면 null)
//   galleryImages·backgroundImage는 수정 화면의 사진 영역이 쓴다. 사진 정리 API에 보낼 ID가 여기 담긴다
// hiddenAt: 숨긴 시각 (404). null이면 공개
public record AdminCharacterDetailResponse(
        Long id,
        String code,
        Long groupId,
        String groupName,
        String name,
        String nameEn,
        String shortBio,
        String bio,
        String initialMessage,
        String channelPreviewText,
        String themeColor,
        String avatarBgColor,
        String profileImageUrl,
        List<AdminCharacterImageResponse> galleryImages,
        AdminCharacterImageResponse backgroundImage,
        String personaProfile,
        Integer personaVersion,
        String voiceId,
        Integer proactiveMinHours,
        Integer proactiveMaxHours,
        OffsetDateTime hiddenAt,
        OffsetDateTime createdAt,
        OffsetDateTime updatedAt) {

    // group: 캐릭터의 소속 그룹. 외래키라 반드시 있지만, 못 찾으면 이름만 비운다
    // images: 그 캐릭터의 사진 전체 (AdminCharacterImageService.getImages)
    public static AdminCharacterDetailResponse of(Character character, CharacterGroup group,
                                                  AdminCharacterImagesResponse images) {
        List<AdminCharacterImageResponse> gallery = images.galleryImages();
        return new AdminCharacterDetailResponse(
                character.getId(),
                character.getCode(),
                character.getGroupId(),
                group == null ? null : group.getName(),
                character.getName(),
                character.getNameEn(),
                character.getShortBio(),
                character.getBio(),
                character.getInitialMessage(),
                character.getChannelPreviewText(),
                character.getThemeColor(),
                character.getAvatarBgColor(),
                gallery.isEmpty() ? null : gallery.get(0).imageUrl(), // characters.profile_image_url 칸은 쓰지 않는다
                gallery,
                images.backgroundImage(),
                character.getPersonaProfile(),
                character.getPersonaVersion(),
                character.getVoiceId(),
                character.getProactiveMinHours(),
                character.getProactiveMaxHours(),
                character.getHiddenAt(),
                character.getCreatedAt(),
                character.getUpdatedAt());
    }
}
