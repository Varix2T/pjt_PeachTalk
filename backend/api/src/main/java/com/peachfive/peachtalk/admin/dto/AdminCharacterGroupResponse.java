package com.peachfive.peachtalk.admin.dto;

import com.peachfive.peachtalk.character.entity.CharacterGroup;

// 관리자가 보는 캐릭터 그룹 (GET·POST /api/admin/character-groups, S15P31C109-357)
// context: 그룹 배경 설정. AI 대화 요청 때 캐릭터 페르소나 앞에 붙는다
public record AdminCharacterGroupResponse(Long id, String code, String name, String context) {

    public static AdminCharacterGroupResponse from(CharacterGroup group) {
        return new AdminCharacterGroupResponse(group.getId(), group.getCode(), group.getName(), group.getContext());
    }
}
