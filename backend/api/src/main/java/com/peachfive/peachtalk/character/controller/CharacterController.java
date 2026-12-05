package com.peachfive.peachtalk.character.controller;

import com.peachfive.peachtalk.character.dto.CharacterResponse;
import com.peachfive.peachtalk.character.service.CharacterService;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 캐릭터 공개 정보 조회. GET /api/characters, GET /api/characters/{characterId}
 * 등록·수정은 관리자 에픽에서 따로 만든다.
 */
@RestController
@RequestMapping("/characters")
public class CharacterController {

    private final CharacterService characterService;

    public CharacterController(CharacterService characterService) {
        this.characterService = characterService;
    }

    @GetMapping
    public List<CharacterResponse> getCharacters() {
        return characterService.getCharacters();
    }

    @GetMapping("/{characterId}")
    public CharacterResponse getCharacter(@PathVariable Long characterId) {
        return characterService.getCharacter(characterId);
    }
}
