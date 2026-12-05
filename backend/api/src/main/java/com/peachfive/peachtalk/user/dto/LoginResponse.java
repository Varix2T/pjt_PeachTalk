package com.peachfive.peachtalk.user.dto;

// 로그인 응답 { member, tokens } (Notion AUTH-2)
public record LoginResponse(MemberSummaryResponse member, TokenResponse tokens) {
}
