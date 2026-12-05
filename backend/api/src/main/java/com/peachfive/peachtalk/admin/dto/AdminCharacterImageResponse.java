package com.peachfive.peachtalk.admin.dto;

import com.peachfive.peachtalk.character.entity.CharacterImage;
import com.peachfive.peachtalk.character.entity.CharacterImageType;

// 관리자가 보는 캐릭터 사진 하나 (S15P31C109-360)
// POST /api/admin/characters/{id}/images 응답, 사진 정리 응답·관리자 캐릭터 상세의 항목
// 앱용 GalleryImageResponse와 달리 id가 숫자(관리자 API 규칙)이고 type이 있다. 키(S3 경로)는 내보내지 않는다
public record AdminCharacterImageResponse(Long id, CharacterImageType type, String imageUrl, Integer sortOrder) {

    // imageUrl: ImageStorage.toUrl(키)로 만든 이미지 조회 API 주소
    public static AdminCharacterImageResponse of(CharacterImage image, String imageUrl) {
        return new AdminCharacterImageResponse(image.getId(), image.getImageType(), imageUrl, image.getSortOrder());
    }
}
