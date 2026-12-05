package com.peachfive.peachtalk.user.service;

import com.peachfive.peachtalk.common.storage.ImageAccessPolicy;
import com.peachfive.peachtalk.user.entity.MemberImageType;
import com.peachfive.peachtalk.user.repository.MemberRepository;
import java.util.Arrays;
import org.springframework.stereotype.Component;

// 회원 프로필·배경 이미지(members/...)는 본인만, 지금 쓰고 있는 이미지만 볼 수 있다 (S15P31C109-207)
// 로그인 회원의 현재 키와 똑같을 때만 허용한다
//  - 다른 회원의 키: 내 키와 다르므로 거부 (키 안의 회원 번호를 따로 해석하지 않는다)
//  - 바꾸기 전 옛 키: 지금 키와 다르므로 거부 (파일이 아직 남아 있어도 못 본다)
// 탈퇴·이용 제한 확인은 조회 API가 MemberAccessChecker로 먼저 한다
@Component
public class MemberImageAccessPolicy implements ImageAccessPolicy {

    // MemberImageType.newKey가 만드는 키의 앞부분
    private static final String KEY_PREFIX = "members/";

    private final MemberRepository memberRepository;

    public MemberImageAccessPolicy(MemberRepository memberRepository) {
        this.memberRepository = memberRepository;
    }

    @Override
    public boolean supports(String key) {
        return key.startsWith(KEY_PREFIX);
    }

    @Override
    public boolean canRead(Long memberId, String key) {
        return memberRepository.findById(memberId)
                .map(member -> Arrays.stream(MemberImageType.values())
                        .anyMatch(type -> key.equals(member.getImageKey(type))))
                .orElse(false);
    }
}
