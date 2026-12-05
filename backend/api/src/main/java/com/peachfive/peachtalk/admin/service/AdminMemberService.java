package com.peachfive.peachtalk.admin.service;

import com.peachfive.peachtalk.admin.dto.AdminMemberDetailResponse;
import com.peachfive.peachtalk.admin.dto.AdminMemberPageResponse;
import com.peachfive.peachtalk.admin.dto.AdminMemberSummaryResponse;
import com.peachfive.peachtalk.admin.repository.AdminMemberSearchRepository;
import com.peachfive.peachtalk.common.exception.BusinessException;
import com.peachfive.peachtalk.common.exception.ErrorCode;
import com.peachfive.peachtalk.subscription.service.SubscriptionService;
import com.peachfive.peachtalk.user.entity.Member;
import com.peachfive.peachtalk.user.entity.MemberRole;
import com.peachfive.peachtalk.user.entity.MemberStatus;
import com.peachfive.peachtalk.user.repository.MemberRepository;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

// 관리자 회원 조회·이용 제한 (S15P31C109-340)
// 관리자인지는 여기서 보지 않는다. /api/admin/** 경로에서 SecurityConfig·AdminAccessInterceptor가 먼저 막는다 (329)
// 회원 정보 수정·강제 탈퇴·관리자 지정은 하지 않는다
@Service
public class AdminMemberService {

    private static final int MAX_SIZE = 100;
    private static final String INVALID_PAGE_MESSAGE = "page는 0 이상, size는 1~" + MAX_SIZE + " 사이로 보내 주세요.";

    private final AdminMemberSearchRepository searchRepository;
    private final MemberRepository memberRepository;
    private final SubscriptionService subscriptionService;

    public AdminMemberService(AdminMemberSearchRepository searchRepository,
                              MemberRepository memberRepository,
                              SubscriptionService subscriptionService) {
        this.searchRepository = searchRepository;
        this.memberRepository = memberRepository;
        this.subscriptionService = subscriptionService;
    }

    // 최근 가입 순(id 내림차순). 탈퇴 회원도 나온다 (상태로 거를 수 있다)
    // page는 0부터, size는 1~100 (범위 밖이면 400, 잘라내지 않는다. 결제 내역 API와 같은 방식)
    @Transactional(readOnly = true)
    public AdminMemberPageResponse getMembers(String keyword, MemberStatus status, int page, int size) {
        if (page < 0 || size < 1 || size > MAX_SIZE) {
            throw new BusinessException(ErrorCode.VALIDATION_FAILED, INVALID_PAGE_MESSAGE);
        }
        String trimmed = (keyword == null || keyword.isBlank()) ? null : keyword.strip();

        Page<Member> members = searchRepository.findAll(
                AdminMemberSearchRepository.matching(trimmed, status),
                PageRequest.of(page, size, Sort.by(Sort.Direction.DESC, "id")));

        return new AdminMemberPageResponse(
                members.map(AdminMemberSummaryResponse::from).getContent(),
                page, size, members.getTotalElements());
    }

    @Transactional(readOnly = true)
    public AdminMemberDetailResponse getMember(Long memberId) {
        return toDetail(find(memberId));
    }

    // 이용 제한(SUSPENDED)·해제(ACTIVE). 이미 그 상태면 그대로 200이다
    // 제한의 효과는 기존 장치가 맡는다: 로그인 차단(AuthService), 받아 둔 토큰은 기능마다 403(MemberAccessChecker),
    // 재발급 때 Refresh Token 삭제(AuthService.reissue), 선제발화 스캔·자동 결제 대상 제외
    @Transactional
    public AdminMemberDetailResponse changeStatus(Long memberId, MemberStatus status) {
        if (status == MemberStatus.WITHDRAWN) {
            throw new BusinessException(ErrorCode.VALIDATION_FAILED, "상태는 정상 또는 이용 제한으로만 바꿀 수 있습니다.");
        }
        Member member = find(memberId);
        if (member.isWithdrawn()) {
            throw new BusinessException(ErrorCode.MEMBER_STATUS_NOT_CHANGEABLE, "탈퇴한 회원의 상태는 바꿀 수 없습니다.");
        }

        if (status == MemberStatus.SUSPENDED) {
            // 관리자 계정(자기 자신 포함)은 제한하지 않는다. 실수로 관리자가 모두 막히면 DB를 직접 고쳐야 한다
            if (member.getRole() == MemberRole.ADMIN) {
                throw new BusinessException(ErrorCode.MEMBER_STATUS_NOT_CHANGEABLE,
                        "관리자 계정은 이용 제한할 수 없습니다. 먼저 관리자 권한을 회수해 주세요.");
            }
            member.suspend();
        } else {
            member.liftSuspension();
        }

        // 응답의 updatedAt이 새 값이 되도록 여기서 DB에 반영한다 (@PreUpdate는 DB에 쓸 때 실행된다)
        return toDetail(memberRepository.saveAndFlush(member));
    }

    private AdminMemberDetailResponse toDetail(Member member) {
        return AdminMemberDetailResponse.of(member, subscriptionService.getCurrentPlanCode(member.getId()));
    }

    private Member find(Long memberId) {
        return memberRepository.findById(memberId)
                .orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND));
    }
}
