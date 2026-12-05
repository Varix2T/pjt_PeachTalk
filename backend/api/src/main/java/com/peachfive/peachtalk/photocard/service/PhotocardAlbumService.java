package com.peachfive.peachtalk.photocard.service;

import com.peachfive.peachtalk.common.security.MemberAccessChecker;
import com.peachfive.peachtalk.common.storage.ImageStorage;
import com.peachfive.peachtalk.photocard.dto.PhotocardResponse;
import com.peachfive.peachtalk.photocard.repository.PhotocardAlbumRepository;
import com.peachfive.peachtalk.photocard.repository.PhotocardAlbumRepository.OwnedPhotocard;
import java.util.List;
import java.util.Optional;
import org.springframework.stereotype.Service;

// 사용자 사진첩: 회원이 얻은 포토카드 조회 (S15P31C109-380)
@Service
public class PhotocardAlbumService {

    private final PhotocardAlbumRepository photocardAlbumRepository;
    private final ImageStorage imageStorage;
    private final MemberAccessChecker memberAccessChecker;

    public PhotocardAlbumService(PhotocardAlbumRepository photocardAlbumRepository, ImageStorage imageStorage,
                                 MemberAccessChecker memberAccessChecker) {
        this.photocardAlbumRepository = photocardAlbumRepository;
        this.imageStorage = imageStorage;
        this.memberAccessChecker = memberAccessChecker;
    }

    // 내 사진첩. 최근에 얻은 카드가 먼저. characterId를 주면 그 캐릭터의 카드만
    public List<PhotocardResponse> getMyPhotocards(Long memberId, Long characterId) {
        // 탈퇴·없는 회원 401, 이용 제한 403 (다른 회원 API와 같은 기준)
        memberAccessChecker.checkUsable(memberId);
        return photocardAlbumRepository.findOwned(memberId, characterId).stream()
                .map(this::toResponse)
                .toList();
    }

    // 방금 얻은 카드 한 장 (메시지 전송 응답에 담는다)
    public Optional<PhotocardResponse> getOwned(Long memberId, Long photocardId) {
        return photocardAlbumRepository.findOwnedOne(memberId, photocardId).map(this::toResponse);
    }

    private PhotocardResponse toResponse(OwnedPhotocard card) {
        return new PhotocardResponse(
                String.valueOf(card.photocardId()),
                String.valueOf(card.characterId()),
                card.gradeCode(),
                card.gradeName(),
                imageStorage.toUrl(card.imageKey()),
                card.acquiredAt());
    }
}
