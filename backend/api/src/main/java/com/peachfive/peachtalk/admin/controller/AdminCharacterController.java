package com.peachfive.peachtalk.admin.controller;

import com.peachfive.peachtalk.admin.dto.AdminCharacterCreateRequest;
import com.peachfive.peachtalk.admin.dto.AdminCharacterDetailResponse;
import com.peachfive.peachtalk.admin.dto.AdminCharacterSummaryResponse;
import com.peachfive.peachtalk.admin.dto.AdminCharacterUpdateRequest;
import com.peachfive.peachtalk.admin.dto.AdminCharacterVisibility;
import com.peachfive.peachtalk.admin.service.AdminCharacterService;
import jakarta.validation.Valid;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 관리자 캐릭터 관리 (S15P31C109-339). /api/admin/characters (context-path /api)
 * /admin/ 으로 시작하는 경로라 자동으로 관리자 전용이다 (SecurityConfig.ADMIN_PATH_PATTERN, 329).
 * 앱이 쓰는 공개 조회는 CharacterController(/api/characters)에 그대로 있다.
 * 신규 등록은 POST /api/admin/characters (357). 캐릭터 삭제는 없고 숨김·숨김 해제만 있다 (404).
 * 갤러리·배경 사진 올리기·정리는 AdminCharacterImageController(/api/admin/characters/{id}/images, 360)에 있다.
 */
@RestController
@RequestMapping("/admin/characters")
public class AdminCharacterController {

    private final AdminCharacterService adminCharacterService;

    public AdminCharacterController(AdminCharacterService adminCharacterService) {
        this.adminCharacterService = adminCharacterService;
    }

    // visibility: VISIBLE(공개, 기본)·HIDDEN(숨김)·ALL (404)
    @GetMapping
    public List<AdminCharacterSummaryResponse> getCharacters(
            @RequestParam(defaultValue = "VISIBLE") AdminCharacterVisibility visibility) {
        return adminCharacterService.getCharacters(visibility);
    }

    @GetMapping("/{characterId}")
    public AdminCharacterDetailResponse getCharacter(@PathVariable Long characterId) {
        return adminCharacterService.getCharacter(characterId);
    }

    // 신규 등록 (357). 등록하면 바로 앱에 노출된다
    @PostMapping
    public ResponseEntity<AdminCharacterDetailResponse> createCharacter(
            @Valid @RequestBody AdminCharacterCreateRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED).body(adminCharacterService.create(request));
    }

    @PatchMapping("/{characterId}")
    public AdminCharacterDetailResponse updateCharacter(@PathVariable Long characterId,
                                                        @Valid @RequestBody AdminCharacterUpdateRequest request) {
        return adminCharacterService.update(characterId, request);
    }

    // 숨김 (404). 이미 숨겼으면 409 CHARACTER_ALREADY_HIDDEN
    @PostMapping("/{characterId}/hide")
    public AdminCharacterDetailResponse hideCharacter(@PathVariable Long characterId) {
        return adminCharacterService.hide(characterId);
    }

    // 숨김 해제 (404). 숨긴 캐릭터가 아니면 409 CHARACTER_NOT_HIDDEN
    @PostMapping("/{characterId}/unhide")
    public AdminCharacterDetailResponse unhideCharacter(@PathVariable Long characterId) {
        return adminCharacterService.unhide(characterId);
    }
}
