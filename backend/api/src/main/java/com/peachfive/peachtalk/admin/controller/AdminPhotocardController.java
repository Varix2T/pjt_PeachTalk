package com.peachfive.peachtalk.admin.controller;

import com.peachfive.peachtalk.admin.dto.AdminPhotocardGradeRequest;
import com.peachfive.peachtalk.admin.dto.AdminPhotocardRatesRequest;
import com.peachfive.peachtalk.admin.dto.AdminPhotocardResponse;
import com.peachfive.peachtalk.admin.dto.AdminPhotocardsResponse;
import com.peachfive.peachtalk.admin.service.AdminPhotocardService;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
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
 * 관리자 포토카드 관리 (S15P31C109-381). 주소가 /admin으로 시작하므로 관리자 전용이다 (329)
 * - GET    /api/admin/characters/{characterId}/photocards        캐릭터의 포토카드와 등급 확률
 * - POST   /api/admin/characters/{characterId}/photocards        포토카드 등록 (multipart: image + gradeCode)
 * - PUT    /api/admin/characters/{characterId}/photocard-rates   등급 확률 저장 (합 100)
 * - PATCH  /api/admin/photocards/{photocardId}                   등급 변경
 * - DELETE /api/admin/photocards/{photocardId}                   삭제 (얻은 회원이 없을 때만)
 */
@RestController
@RequestMapping("/admin")
public class AdminPhotocardController {

    private final AdminPhotocardService adminPhotocardService;

    public AdminPhotocardController(AdminPhotocardService adminPhotocardService) {
        this.adminPhotocardService = adminPhotocardService;
    }

    @GetMapping("/characters/{characterId}/photocards")
    public AdminPhotocardsResponse getPhotocards(@PathVariable Long characterId) {
        return adminPhotocardService.getPhotocards(characterId);
    }

    // image·gradeCode가 빠져도 여기서 막지 않고 서비스가 400 문구로 거절한다
    @PostMapping(value = "/characters/{characterId}/photocards", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<AdminPhotocardResponse> register(
            @PathVariable Long characterId,
            @RequestPart(value = "image", required = false) MultipartFile image,
            @RequestParam(value = "gradeCode", required = false) String gradeCode) {
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(adminPhotocardService.register(characterId, gradeCode, image));
    }

    @PutMapping("/characters/{characterId}/photocard-rates")
    public AdminPhotocardsResponse saveGradeRates(@PathVariable Long characterId,
                                                  @RequestBody AdminPhotocardRatesRequest request) {
        return adminPhotocardService.saveGradeRates(characterId, request);
    }

    @PatchMapping("/photocards/{photocardId}")
    public AdminPhotocardResponse changeGrade(@PathVariable Long photocardId,
                                              @RequestBody AdminPhotocardGradeRequest request) {
        return adminPhotocardService.changeGrade(photocardId, request.gradeCode());
    }

    @DeleteMapping("/photocards/{photocardId}")
    public ResponseEntity<Void> delete(@PathVariable Long photocardId) {
        adminPhotocardService.delete(photocardId);
        return ResponseEntity.noContent().build();
    }
}
