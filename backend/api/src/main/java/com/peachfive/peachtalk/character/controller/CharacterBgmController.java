package com.peachfive.peachtalk.character.controller;

import com.peachfive.peachtalk.character.service.CharacterBgmService;
import com.peachfive.peachtalk.common.security.LoginMember;
import org.springframework.core.io.Resource;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class CharacterBgmController {
    private final CharacterBgmService service;

    public CharacterBgmController(CharacterBgmService service) {
        this.service = service;
    }

    @GetMapping("/characters/{characterId}/bgm")
    public ResponseEntity<Resource> get(@AuthenticationPrincipal LoginMember member, @PathVariable Long characterId) {
        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType("audio/wav"))
                .cacheControl(CacheControl.noStore())
                .body(service.read(member.memberId(), characterId));
    }
}
