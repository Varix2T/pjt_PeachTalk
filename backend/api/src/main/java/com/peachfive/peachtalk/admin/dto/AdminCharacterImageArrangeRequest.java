package com.peachfive.peachtalk.admin.dto;

import java.util.List;

// 관리자 캐릭터 사진 정리 요청 (PUT /api/admin/characters/{id}/images, S15P31C109-360)
// galleryImageIds: 남길 갤러리 사진 ID를 보여 줄 순서대로. 빠진 사진은 삭제. 모두 지우려면 빈 배열
// backgroundImageId: 남길 배경(지금 배경의 ID). null이거나 보내지 않으면 배경 삭제
// 필수·중복·소속 검사는 AdminCharacterImageService가 명세의 400 문구로 한다 (여기에 @NotNull을 두지 않는다)
public record AdminCharacterImageArrangeRequest(List<Long> galleryImageIds, Long backgroundImageId) {
}
