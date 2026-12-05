package com.peachfive.peachtalk.character.dto;

import com.peachfive.peachtalk.character.entity.Character;
import java.util.List;

/**
 * 앱에 내보내는 캐릭터 공개 정보. 앱 문서 frontend/docs/api/API_INTEGRATION_GUIDE.md 3.2 기준.
 * 페르소나 설정(personaProfile·personaVersion)은 여기 넣지 않는다.
 * id는 앱 공통 규격에 따라 JSON 문자열로 내보낸다.
 *
 * 사진 세 필드는 목록 조회와 상세 조회가 같은 값이다 (S15P31C109-359).
 * 앱이 목록 데이터로 먼저 그리고(프로필 화면은 목록 데이터만 씀) 상세 응답으로 바꾸기 때문이다.
 * - profileImageUrl: 대표(아바타) 사진. 따로 저장하지 않고 갤러리 1순위 사진 주소를 쓴다. 갤러리가 비면 null
 *   (characters.profile_image_url 칸은 쓰지 않는다)
 * - backgroundImageUrl: 프로필 화면 배경. 관리자가 따로 지정한 사진. 없으면 null
 * - galleryImages: 상세 화면 갤러리. sortOrder 순서. 없으면 빈 배열
 *
 * groupCode: 소속 그룹 코드(character_groups.code, 예: peachgirls). 앱이 그룹별 화면(공식 채널 등)을
 * 그 그룹 캐릭터에게만 보여 줄 때 쓴다. 캐릭터는 등록할 때 그룹이 정해지고 바뀌지 않는다
 */
public record CharacterResponse(
        String id,
        String code,
        String groupCode,
        String name,
        String englishName,
        String shortBio,
        String bio,
        String initialMessage,
        String channelPreviewText,
        String themeColor,
        String avatarBg,
        String profileImageUrl,
        String backgroundImageUrl,
        List<GalleryImageResponse> galleryImages,
        boolean bgmAvailable
) {
    // from(...): characters 테이블에서 공개 필드만 CharacterResponse에 담고 String 변환까지 함
    // 사진 주소는 서비스가 만들어 넘긴다 (galleryImages는 sortOrder 순서로 정렬된 것)
    public static CharacterResponse from(Character character,
                                         String groupCode,
                                         List<GalleryImageResponse> galleryImages,
                                         String backgroundImageUrl) {
        String profileImageUrl = galleryImages.isEmpty() ? null : galleryImages.get(0).imageUrl();
        return new CharacterResponse(
                String.valueOf(character.getId()), // 앱 쪽에서 ID를 문자열로 다루기 때문에 변환
                character.getCode(),
                groupCode,
                character.getName(),
                character.getNameEn(),
                character.getShortBio(),
                character.getBio(),
                character.getInitialMessage(),
                character.getChannelPreviewText(),
                character.getThemeColor(),
                character.getAvatarBgColor(),
                profileImageUrl,
                backgroundImageUrl,
                galleryImages,
                character.hasBgm()
        );
    }
}
