package com.peachfive.peachtalk.admin.dto;

import java.util.List;

// 캐릭터 사진 전체 (PUT /api/admin/characters/{id}/images 응답, S15P31C109-360)
// galleryImages: sort_order 순서. 없으면 빈 목록
// backgroundImage: 캐릭터당 1장. 없으면 null
public record AdminCharacterImagesResponse(List<AdminCharacterImageResponse> galleryImages,
                                           AdminCharacterImageResponse backgroundImage) {
}
