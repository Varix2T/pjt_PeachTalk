package com.peachfive.peachtalk.admin.controller;

import com.peachfive.peachtalk.admin.dto.AdminCharacterGroupCreateRequest;
import com.peachfive.peachtalk.admin.dto.AdminCharacterGroupResponse;
import com.peachfive.peachtalk.admin.service.AdminCharacterService;
import jakarta.validation.Valid;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 관리자 캐릭터 그룹 조회·등록 (S15P31C109-357). /api/admin/character-groups (context-path /api)
 * /admin/ 으로 시작하는 경로라 자동으로 관리자 전용이다 (SecurityConfig.ADMIN_PATH_PATTERN, 329).
 * 캐릭터를 등록할 때 소속 그룹을 고르거나 새로 만드는 데 쓴다. 그룹 수정·삭제는 없다.
 */
@RestController
@RequestMapping("/admin/character-groups")
public class AdminCharacterGroupController {

    private final AdminCharacterService adminCharacterService;

    public AdminCharacterGroupController(AdminCharacterService adminCharacterService) {
        this.adminCharacterService = adminCharacterService;
    }

    @GetMapping
    public List<AdminCharacterGroupResponse> getGroups() {
        return adminCharacterService.getGroups();
    }

    @PostMapping
    public ResponseEntity<AdminCharacterGroupResponse> createGroup(
            @Valid @RequestBody AdminCharacterGroupCreateRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED).body(adminCharacterService.createGroup(request));
    }
}
