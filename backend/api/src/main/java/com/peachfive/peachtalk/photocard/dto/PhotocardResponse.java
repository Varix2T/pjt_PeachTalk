package com.peachfive.peachtalk.photocard.dto;

import java.time.OffsetDateTime;

/**
 * 회원이 얻은 포토카드 한 장 (S15P31C109-380). 사진첩 조회와 메시지 전송 응답(acquiredPhotocard)이 같이 쓴다.
 * id·characterId는 앱 공통 규격에 따라 JSON 문자열로 내보낸다.
 * imageUrl은 이미지 조회 API(GET /api/images/{키}) 주소라 앱이 Authorization 헤더를 붙여 부른다. 본인이 얻은 카드만 열린다.
 * gradeCode는 LEGENDARY / RARE / COMMON, gradeName은 화면에 보여 줄 이름(전설·희귀·일반)이다.
 */
public record PhotocardResponse(
        String id,
        String characterId,
        String gradeCode,
        String gradeName,
        String imageUrl,
        OffsetDateTime acquiredAt
) {
}
