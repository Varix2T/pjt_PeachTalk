package com.peachfive.peachtalk.character.dto;

/**
 * 캐릭터 갤러리 사진 한 장 (S15P31C109-359). CharacterResponse.galleryImages에 sortOrder 순서로 담긴다.
 * id는 앱 공통 규격에 따라 JSON 문자열로 내보낸다.
 * imageUrl은 이미지 조회 API(GET /api/images/{키}) 주소라 앱이 Authorization 헤더를 붙여 부른다.
 * 사진 이름(label)·크기(width·height)는 내보내지 않는다.
 */
public record GalleryImageResponse(
        String id,
        String imageUrl,
        int sortOrder
) {
}
