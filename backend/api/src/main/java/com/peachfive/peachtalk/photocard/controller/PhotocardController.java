package com.peachfive.peachtalk.photocard.controller;

import com.peachfive.peachtalk.common.security.LoginMember;
import com.peachfive.peachtalk.photocard.dto.PhotocardResponse;
import com.peachfive.peachtalk.photocard.service.PhotocardAlbumService;
import java.util.List;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 사용자 사진첩 (S15P31C109-380). GET /api/photocards/me
 * 로그인한 회원이 얻은 포토카드를 최근에 얻은 순서로 준다. ?characterId=3 을 붙이면 그 캐릭터의 카드만 준다.
 * 포토카드는 대화 50회마다 서버가 지급한다 (379). 등록·등급·확률은 관리자 API(381)가 맡는다.
 */
@RestController
@RequestMapping("/photocards")
public class PhotocardController {

    private final PhotocardAlbumService photocardAlbumService;

    public PhotocardController(PhotocardAlbumService photocardAlbumService) {
        this.photocardAlbumService = photocardAlbumService;
    }

    @GetMapping("/me")
    public List<PhotocardResponse> getMyPhotocards(@AuthenticationPrincipal LoginMember loginMember,
                                                   @RequestParam(required = false) Long characterId) {
        return photocardAlbumService.getMyPhotocards(loginMember.memberId(), characterId);
    }
}
