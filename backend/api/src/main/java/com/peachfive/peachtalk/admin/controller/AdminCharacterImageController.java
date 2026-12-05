package com.peachfive.peachtalk.admin.controller;

import com.peachfive.peachtalk.admin.dto.AdminCharacterImageArrangeRequest;
import com.peachfive.peachtalk.admin.dto.AdminCharacterImageResponse;
import com.peachfive.peachtalk.admin.dto.AdminCharacterImagesResponse;
import com.peachfive.peachtalk.admin.service.AdminCharacterImageService;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

/**
 * 관리자 캐릭터 갤러리·배경 사진 (S15P31C109-360). /api/admin/characters/{id}/images (context-path /api)
 * /admin/ 으로 시작하는 경로라 자동으로 관리자 전용이다 (329).
 * - POST: 사진 한 장 올리기 (multipart image + type). 바로 반영된다
 * - PUT: 사진 정리 (보낸 순서대로 순서 변경, 빠진 사진 삭제)
 * 지금 사진 목록은 관리자 캐릭터 상세(GET /api/admin/characters/{id})의 galleryImages·backgroundImage로 받는다
 */
@RestController
@RequestMapping("/admin/characters/{characterId}/images")
public class AdminCharacterImageController {

    private final AdminCharacterImageService adminCharacterImageService;

    public AdminCharacterImageController(AdminCharacterImageService adminCharacterImageService) {
        this.adminCharacterImageService = adminCharacterImageService;
    }

    // image·type이 빠져도 여기서 막지 않고 서비스가 명세의 400 문구로 거절한다
    @PostMapping(consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<AdminCharacterImageResponse> upload(
            @PathVariable Long characterId,
            @RequestPart(value = "image", required = false) MultipartFile image,
            @RequestParam(value = "type", required = false) String type) {
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(adminCharacterImageService.upload(characterId, type, image));
    }

    @PutMapping
    public AdminCharacterImagesResponse arrange(@PathVariable Long characterId,
                                                @RequestBody AdminCharacterImageArrangeRequest request) {
        return adminCharacterImageService.arrange(characterId, request.galleryImageIds(), request.backgroundImageId());
    }
}
