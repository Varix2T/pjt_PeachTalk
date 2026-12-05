package com.peachfive.peachtalk.admin.dto;

import java.time.OffsetDateTime;

// 관리자가 보는 포토카드 한 장 (S15P31C109-381). ID는 다른 관리자 응답처럼 숫자다
// imageUrl: 이미지 조회 API(GET /api/images/{키}) 주소. 관리자는 얻지 않은 카드도 볼 수 있다
// ownerCount: 이 카드를 얻은 회원 수. 1명이라도 있으면 삭제할 수 없다
public record AdminPhotocardResponse(
        Long id,
        Long characterId,
        String gradeCode,
        String gradeName,
        String imageUrl,
        long ownerCount,
        OffsetDateTime createdAt) {
}
