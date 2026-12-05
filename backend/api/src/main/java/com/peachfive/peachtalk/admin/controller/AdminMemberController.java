package com.peachfive.peachtalk.admin.controller;

import com.peachfive.peachtalk.admin.dto.AdminMemberDetailResponse;
import com.peachfive.peachtalk.admin.dto.AdminMemberPageResponse;
import com.peachfive.peachtalk.admin.dto.AdminMemberStatusRequest;
import com.peachfive.peachtalk.admin.service.AdminMemberService;
import com.peachfive.peachtalk.user.entity.MemberStatus;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 관리자 회원 관리 (S15P31C109-340). /api/admin/members (context-path /api)
 * /admin/ 으로 시작하는 경로라 자동으로 관리자 전용이다 (SecurityConfig.ADMIN_PATH_PATTERN, 329).
 * 회원 본인이 쓰는 API는 MemberController(/api/members/me)에 그대로 있다.
 */
@RestController
@RequestMapping("/admin/members")
public class AdminMemberController {

    private final AdminMemberService adminMemberService;

    public AdminMemberController(AdminMemberService adminMemberService) {
        this.adminMemberService = adminMemberService;
    }

    // keyword: 이메일·닉네임에 들어 있는 글자 (선택), status: ACTIVE·SUSPENDED·WITHDRAWN (선택)
    @GetMapping
    public AdminMemberPageResponse getMembers(@RequestParam(required = false) String keyword,
                                              @RequestParam(required = false) MemberStatus status,
                                              @RequestParam(defaultValue = "0") int page,
                                              @RequestParam(defaultValue = "20") int size) {
        return adminMemberService.getMembers(keyword, status, page, size);
    }

    @GetMapping("/{memberId}")
    public AdminMemberDetailResponse getMember(@PathVariable Long memberId) {
        return adminMemberService.getMember(memberId);
    }

    @PatchMapping("/{memberId}/status")
    public AdminMemberDetailResponse changeStatus(@PathVariable Long memberId,
                                                  @Valid @RequestBody AdminMemberStatusRequest request) {
        return adminMemberService.changeStatus(memberId, request.status());
    }
}
