package com.peachfive.peachtalk.photocard.service;

import com.peachfive.peachtalk.common.storage.ImageAccessPolicy;
import com.peachfive.peachtalk.photocard.repository.PhotocardAlbumRepository;
import com.peachfive.peachtalk.user.entity.MemberRole;
import com.peachfive.peachtalk.user.repository.MemberRepository;
import org.springframework.stereotype.Component;

// 포토카드 이미지(photocards/...)는 그 카드를 얻은 회원만 볼 수 있다 (S15P31C109-380)
// 아직 얻지 못한 카드, 없는 카드는 모두 거부한다 (조회 API가 404로 답한다. 카드가 있는지조차 알려 주지 않는다)
// 관리자는 등록된 카드를 모두 볼 수 있다 (관리자 화면에서 등록한 카드를 확인해야 한다, S15P31C109-381)
//  - 역할은 토큰이 아니라 DB에서 다시 읽는다 (관리자 권한을 회수하면 바로 막힌다)
//  - 지워진 카드(DB에 없는 키)는 관리자도 볼 수 없다
// 탈퇴·이용 제한 확인은 조회 API가 MemberAccessChecker로 먼저 한다
@Component
public class PhotocardImageAccessPolicy implements ImageAccessPolicy {

    // 포토카드 이미지 키의 앞부분. 예) photocards/3/7f3a9c2e.png
    private static final String KEY_PREFIX = "photocards/";

    private final PhotocardAlbumRepository photocardAlbumRepository;
    private final MemberRepository memberRepository;

    public PhotocardImageAccessPolicy(PhotocardAlbumRepository photocardAlbumRepository,
                                      MemberRepository memberRepository) {
        this.photocardAlbumRepository = photocardAlbumRepository;
        this.memberRepository = memberRepository;
    }

    @Override
    public boolean supports(String key) {
        return key.startsWith(KEY_PREFIX);
    }

    @Override
    public boolean canRead(Long memberId, String key) {
        return photocardAlbumRepository.ownsImage(memberId, key)
                || (isAdmin(memberId) && photocardAlbumRepository.existsImage(key));
    }

    private boolean isAdmin(Long memberId) {
        return memberRepository.findById(memberId)
                .map(member -> member.getRole() == MemberRole.ADMIN)
                .orElse(false);
    }
}
