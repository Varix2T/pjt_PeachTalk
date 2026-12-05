package com.peachfive.peachtalk.admin.dto;

import com.peachfive.peachtalk.character.entity.Character;
import java.time.OffsetDateTime;

// 관리자 캐릭터 목록의 한 줄 (GET /api/admin/characters, S15P31C109-339)
// 긴 본문(상세 소개·페르소나)은 넣지 않는다. 상세는 AdminCharacterDetailResponse
// groupName: 소속 그룹 이름 (357). 여러 IP의 캐릭터가 섞여 있을 때 구분하는 데 쓴다
// hiddenAt: 숨긴 시각 (404). null이면 공개
public record AdminCharacterSummaryResponse(
        Long id,
        String code,
        String groupName,
        String name,
        String nameEn,
        String shortBio,
        String voiceId,
        Integer personaVersion,
        Integer proactiveMinHours,
        Integer proactiveMaxHours,
        OffsetDateTime hiddenAt,
        OffsetDateTime updatedAt) {

    public static AdminCharacterSummaryResponse of(Character character, String groupName) {
        return new AdminCharacterSummaryResponse(
                character.getId(),
                character.getCode(),
                groupName,
                character.getName(),
                character.getNameEn(),
                character.getShortBio(),
                character.getVoiceId(),
                character.getPersonaVersion(),
                character.getProactiveMinHours(),
                character.getProactiveMaxHours(),
                character.getHiddenAt(),
                character.getUpdatedAt());
    }
}
