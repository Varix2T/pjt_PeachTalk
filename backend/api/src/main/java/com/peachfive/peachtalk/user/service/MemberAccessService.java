package com.peachfive.peachtalk.user.service;

import com.peachfive.peachtalk.common.exception.BusinessException;
import com.peachfive.peachtalk.common.exception.ErrorCode;
import com.peachfive.peachtalk.common.security.MemberAccessChecker;
import com.peachfive.peachtalk.user.entity.Member;
import com.peachfive.peachtalk.user.entity.MemberRole;
import com.peachfive.peachtalk.user.entity.MemberStatus;
import com.peachfive.peachtalk.user.repository.MemberRepository;
import org.springframework.stereotype.Service;

// 로그인한 회원이 서비스를 쓸 수 있는지 확인 (MemberAccessChecker 구현)
// 회원 기능(MemberService)과 다른 기능(구독 등)이 같은 기준으로 막히도록 판단을 여기 한 곳에 둔다
// JWT 필터가 아니라 기능에서 막는 이유: 필터에서 막으면 이용 제한 회원이 로그아웃도 못 한다
// 트랜잭션은 부르는 쪽 것을 그대로 쓴다 (MemberService의 수정 트랜잭션 안에서 불러도 같은 회원 객체를 받도록)
@Service
public class MemberAccessService implements MemberAccessChecker {

    private final MemberRepository memberRepository;

    public MemberAccessService(MemberRepository memberRepository) {
        this.memberRepository = memberRepository;
    }

    @Override
    public void checkUsable(Long memberId) {
        getUsableMember(memberId);
    }

    @Override
    public boolean isUsable(Long memberId) {
        return memberRepository.findById(memberId)
                .filter(member -> !member.isWithdrawn() && !member.isSuspended())
                .isPresent();
    }

    @Override
    public void checkAdmin(Long memberId) {
        Member member = getUsableMember(memberId);
        if (member.getRole() != MemberRole.ADMIN) {
            throw new BusinessException(ErrorCode.ADMIN_REQUIRED);
        }
    }

    // 쓸 수 있는 회원을 돌려준다
    // - 없음·탈퇴: 401 UNAUTHORIZED → 앱이 로그인 화면으로 보낸다
    // - 이용 제한: 403 MEMBER_SUSPENDED
    public Member getUsableMember(Long memberId) {
        Member member = memberRepository.findById(memberId)
                .filter(found -> found.getStatus() != MemberStatus.WITHDRAWN)
                .orElseThrow(() -> new BusinessException(ErrorCode.UNAUTHORIZED));
        if (member.isSuspended()) {
            throw new BusinessException(ErrorCode.MEMBER_SUSPENDED);
        }
        return member;
    }
}
