package com.peachfive.peachtalk.admin.dto;

// 관리자 캐릭터 목록의 공개 상태 필터 (GET /api/admin/characters?visibility=, S15P31C109-404)
// VISIBLE: 공개(앱에 보이는) 캐릭터만 (기본), HIDDEN: 숨긴 캐릭터만, ALL: 전부
public enum AdminCharacterVisibility {
    VISIBLE,
    HIDDEN,
    ALL
}
