package com.peachfive.peachtalk.subscription.controller;

import com.peachfive.peachtalk.common.security.LoginMember;
import com.peachfive.peachtalk.common.security.MemberAccessChecker;
import com.peachfive.peachtalk.subscription.dto.CardListResponse;
import com.peachfive.peachtalk.subscription.service.CardService;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

// /api/cards/* (context-path /api). 모두 로그인 필요 (SecurityConfig 공개 주소에 없음)
// 탈퇴 회원은 401, 이용 제한 회원은 403
@RestController
@RequestMapping("/cards")
public class CardController {

    private final CardService cardService;
    private final MemberAccessChecker memberAccessChecker;

    public CardController(CardService cardService, MemberAccessChecker memberAccessChecker) {
        this.cardService = cardService;
        this.memberAccessChecker = memberAccessChecker;
    }

    // CARD-1 내 카드 목록
    @GetMapping
    public ResponseEntity<CardListResponse> getMyCards(@AuthenticationPrincipal LoginMember loginMember) {
        memberAccessChecker.checkUsable(loginMember.memberId());
        return ResponseEntity.ok(cardService.getMyCards(loginMember.memberId()));
    }

    // CARD-2 카드 삭제. cardId가 숫자가 아니면 400 INVALID_REQUEST (GlobalExceptionHandler)
    @DeleteMapping("/{cardId}")
    public ResponseEntity<Void> deleteMyCard(@AuthenticationPrincipal LoginMember loginMember,
                                             @PathVariable Long cardId) {
        memberAccessChecker.checkUsable(loginMember.memberId());
        cardService.deleteMyCard(loginMember.memberId(), cardId);
        return ResponseEntity.noContent().build();
    }
}
