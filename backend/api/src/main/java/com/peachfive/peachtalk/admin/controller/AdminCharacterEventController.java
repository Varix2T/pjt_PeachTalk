package com.peachfive.peachtalk.admin.controller;

import com.peachfive.peachtalk.admin.dto.AdminCharacterEventCreateRequest;
import com.peachfive.peachtalk.admin.dto.AdminCharacterEventResponse;
import com.peachfive.peachtalk.admin.dto.AdminCharacterEventUpdateRequest;
import com.peachfive.peachtalk.admin.service.AdminCharacterEventService;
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
import org.springframework.web.bind.annotation.RestController;

/**
 * 관리자 캐릭터 이벤트 메시지 (S15P31C109-418). 주소가 /admin으로 시작하므로 관리자 전용이다 (329)
 * - GET   /api/admin/characters/{characterId}/events   이벤트 목록과 발송 결과 (보낼 시각 최신순)
 * - POST  /api/admin/characters/{characterId}/events   등록
 * - PATCH /api/admin/events/{eventId}                  보낸 값만 수정 (보낼 예정일 때만)
 * - POST  /api/admin/events/{eventId}/cancel           취소 (보낼 예정일 때만)
 * 삭제는 없다: 보낸 메시지가 이벤트를 가리킨다. 보내는 것은 배치 서버다
 */
@RestController
@RequestMapping("/admin")
public class AdminCharacterEventController {

    private final AdminCharacterEventService adminCharacterEventService;

    public AdminCharacterEventController(AdminCharacterEventService adminCharacterEventService) {
        this.adminCharacterEventService = adminCharacterEventService;
    }

    @GetMapping("/characters/{characterId}/events")
    public List<AdminCharacterEventResponse> getEvents(@PathVariable Long characterId) {
        return adminCharacterEventService.getEvents(characterId);
    }

    @PostMapping("/characters/{characterId}/events")
    public ResponseEntity<AdminCharacterEventResponse> create(
            @PathVariable Long characterId, @Valid @RequestBody AdminCharacterEventCreateRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED).body(adminCharacterEventService.create(characterId, request));
    }

    @PatchMapping("/events/{eventId}")
    public AdminCharacterEventResponse update(@PathVariable Long eventId,
                                              @Valid @RequestBody AdminCharacterEventUpdateRequest request) {
        return adminCharacterEventService.update(eventId, request);
    }

    @PostMapping("/events/{eventId}/cancel")
    public AdminCharacterEventResponse cancel(@PathVariable Long eventId) {
        return adminCharacterEventService.cancel(eventId);
    }
}
