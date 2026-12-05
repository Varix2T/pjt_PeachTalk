package com.peachfive.peachtalk.user.controller;

import com.peachfive.peachtalk.common.security.LoginMember;
import com.peachfive.peachtalk.user.dto.MemberResponse;
import com.peachfive.peachtalk.user.dto.UpdateMemberRequest;
import com.peachfive.peachtalk.user.dto.WithdrawMemberRequest;
import com.peachfive.peachtalk.user.service.MemberService;
import jakarta.validation.Valid;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

// /api/members/* (context-path /api). 모두 로그인 필요 (SecurityConfig 공개 주소에 없음)
@RestController
@RequestMapping("/members")
public class MemberController {

    private final MemberService memberService;

    public MemberController(MemberService memberService) {
        this.memberService = memberService;
    }

    // AUTH-5 내 정보 조회
    @GetMapping("/me")
    public ResponseEntity<MemberResponse> getMe(@AuthenticationPrincipal LoginMember loginMember) {
        return ResponseEntity.ok(memberService.getMe(loginMember.memberId()));
    }

    // AUTH-6 내 정보 수정. multipart/form-data: request(JSON 파트, 선택) + 이미지 파트(선택)
    // 이미지만 바꿀 때는 request 파트 없이 보낼 수 있다
    @PatchMapping(value = "/me", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<MemberResponse> updateMe(
            @AuthenticationPrincipal LoginMember loginMember,
            @Valid @RequestPart(value = "request", required = false) UpdateMemberRequest request,
            @RequestPart(value = "profileImage", required = false) MultipartFile profileImage,
            @RequestPart(value = "backgroundImage", required = false) MultipartFile backgroundImage) {
        return ResponseEntity.ok(memberService.updateMe(loginMember.memberId(), request, profileImage, backgroundImage));
    }

    // AUTH-7 회원 탈퇴. application/json, 성공하면 204 (본문 없음)
    // 앱은 성공 후 저장해 둔 토큰을 지우고 로그인 화면으로 보낸다 (서버는 Refresh Token을 모두 지운다)
    @PostMapping("/me/withdrawal")
    public ResponseEntity<Void> withdraw(@AuthenticationPrincipal LoginMember loginMember,
                                         @Valid @RequestBody WithdrawMemberRequest request) {
        memberService.withdraw(loginMember.memberId(), request);
        return ResponseEntity.noContent().build();
    }
}
