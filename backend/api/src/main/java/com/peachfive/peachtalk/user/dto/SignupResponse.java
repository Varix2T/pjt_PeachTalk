package com.peachfive.peachtalk.user.dto;

// 회원가입 응답 { member, tokens } (Notion AUTH-1). 가입 직후 바로 로그인 상태가 된다
public record SignupResponse(MemberResponse member, TokenResponse tokens) {
}
