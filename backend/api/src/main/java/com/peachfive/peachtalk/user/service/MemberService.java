package com.peachfive.peachtalk.user.service;

import com.peachfive.peachtalk.common.exception.BusinessException;
import com.peachfive.peachtalk.common.exception.ErrorCode;
import com.peachfive.peachtalk.common.storage.ImageFile;
import com.peachfive.peachtalk.subscription.service.SubscriptionService;
import com.peachfive.peachtalk.subscription.service.SubscriptionWithdrawalService;
import com.peachfive.peachtalk.user.dto.MemberResponse;
import com.peachfive.peachtalk.user.dto.UpdateMemberRequest;
import com.peachfive.peachtalk.user.dto.WithdrawMemberRequest;
import com.peachfive.peachtalk.user.entity.Member;
import com.peachfive.peachtalk.user.entity.MemberImageType;
import com.peachfive.peachtalk.user.entity.MemberStatus;
import com.peachfive.peachtalk.user.repository.MemberRepository;
import com.peachfive.peachtalk.user.repository.PushTokenRepository;
import java.time.OffsetDateTime;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.multipart.MultipartFile;

// 내 정보 조회·수정·회원 탈퇴 (마이페이지)
@Service
public class MemberService {

    private static final Logger log = LoggerFactory.getLogger(MemberService.class);

    private final MemberRepository memberRepository;
    private final SubscriptionService subscriptionService;
    private final MemberImageService memberImageService;
    private final PasswordEncoder passwordEncoder;
    private final RefreshTokenService refreshTokenService;
    private final AiMemberEventClient aiMemberEventClient;
    private final MemberAccessService memberAccessService;
    private final SubscriptionWithdrawalService subscriptionWithdrawalService;
    private final AiGuardrailClient aiGuardrailClient;
    private final PushTokenRepository pushTokenRepository;

    public MemberService(MemberRepository memberRepository, SubscriptionService subscriptionService,
                         MemberImageService memberImageService, PasswordEncoder passwordEncoder,
                         RefreshTokenService refreshTokenService, AiMemberEventClient aiMemberEventClient,
                         MemberAccessService memberAccessService,
                         SubscriptionWithdrawalService subscriptionWithdrawalService,
                         AiGuardrailClient aiGuardrailClient, PushTokenRepository pushTokenRepository) {
        this.memberRepository = memberRepository;
        this.subscriptionService = subscriptionService;
        this.memberImageService = memberImageService;
        this.passwordEncoder = passwordEncoder;
        this.refreshTokenService = refreshTokenService;
        this.aiMemberEventClient = aiMemberEventClient;
        this.memberAccessService = memberAccessService;
        this.subscriptionWithdrawalService = subscriptionWithdrawalService;
        this.aiGuardrailClient = aiGuardrailClient;
        this.pushTokenRepository = pushTokenRepository;
    }

    // AUTH-5 내 정보 조회
    @Transactional(readOnly = true)
    public MemberResponse getMe(Long memberId) {
        Member member = findUsableMember(memberId);
        return memberImageService.toMemberResponse(member, subscriptionService.getCurrentPlanCode(member.getId()));
    }

    // AUTH-6 내 정보 수정. 보낸 값만 바꾼다
    // - request 파트·이미지 파트가 모두 없거나 값이 null이면 아무것도 바꾸지 않고 현재 정보를 돌려준다
    // - 생일은 수정할 수 없다 (요청 DTO에 필드가 없어 보내도 무시된다)
    // - 이미지: 파일을 보내면 교체, remove…Image=true면 삭제, 둘을 함께 보내면 400
    // 순서: 회원 확인 → 파일 검사 → 닉네임 중복 확인 → 업로드 → DB 저장
    //       (검사·중복 확인에서 거부되는 요청은 파일을 올리지 않는다)
    @Transactional
    public MemberResponse updateMe(Long memberId, UpdateMemberRequest request,
                                   MultipartFile profileImage, MultipartFile backgroundImage) {
        Member member = findUsableMember(memberId);

        ImageFile newProfile = memberImageService.validate(profileImage);
        ImageFile newBackground = memberImageService.validate(backgroundImage);
        boolean removeProfile = request != null && Boolean.TRUE.equals(request.removeProfileImage());
        boolean removeBackground = request != null && Boolean.TRUE.equals(request.removeBackgroundImage());
        memberImageService.checkNotConflicting(newProfile, removeProfile, MemberImageType.PROFILE);
        memberImageService.checkNotConflicting(newBackground, removeBackground, MemberImageType.BACKGROUND);

        if (request != null) {
            if (request.nickname() != null && !request.nickname().equals(member.getNickname())) {
                changeNickname(member, request.nickname());
            }
            if (request.statusMessage() != null) {
                member.changeStatusMessage(request.statusMessage());
            }
        }
        memberImageService.apply(member, MemberImageType.PROFILE, newProfile, removeProfile);
        memberImageService.apply(member, MemberImageType.BACKGROUND, newBackground, removeBackground);
        saveMember(member);

        return memberImageService.toMemberResponse(member, subscriptionService.getCurrentPlanCode(member.getId()));
    }

    // AUTH-7 회원 탈퇴. 행은 지우지 않고 상태만 WITHDRAWN으로 바꾼다
    // 검사 순서: 회원 확인(없음·탈퇴 401) → 비밀번호(틀리면 400) → 갱신 결제 처리 중(409 RENEWAL_PAYMENT_IN_PROGRESS)
    //          → 유료 구독 확인(미확인 409 ACTIVE_SUBSCRIPTION_NOT_CONFIRMED)
    //  - 이용 제한 회원도 탈퇴할 수 있다
    //  - 비밀번호를 먼저 보는 이유: 본인 확인 전에는 구독 여부를 알려 주지 않는다
    // 트랜잭션 안: 자동 갱신 계약 종료(WITHDRAWN), 상태·탈퇴 시각·사유 저장, 이미지 키 비우기, 기기 토큰(푸시) 전부 삭제
    //  - 기기 토큰은 DB 행이라 커밋 후가 아니라 트랜잭션 안에서 지운다 (409로 끝나면 같이 롤백된다. S15P31C109-280)
    //  - 계약 종료는 비밀번호 확인 직후, 유료 구독 확인보다 먼저 한다
    //    회원 결제 행(payment_customers)을 잠그므로 구독 시작이 진행 중이면 끝날 때까지 기다린 뒤 구독 여부를 본다
    //    → 방금 시작된 유료 구독도 확인(409) 대상이 된다. 409로 끝나면 계약 종료도 함께 롤백된다
    // 커밋 후: 이미지 파일 삭제(MemberImageService), Refresh Token 전체 삭제, AI 서비스에 탈퇴 알림, 저장 카드(빌링키) 삭제
    //  - 커밋 후 작업이 실패해도 탈퇴는 되돌리지 않고 로그만 남긴다 (탈퇴 회원은 이미 로그인·재발급이 막혀 있다)
    @Transactional
    public void withdraw(Long memberId, WithdrawMemberRequest request) {
        Member member = memberRepository.findById(memberId)
                .filter(found -> !found.isWithdrawn())
                .orElseThrow(() -> new BusinessException(ErrorCode.UNAUTHORIZED));
        if (!passwordEncoder.matches(request.password(), member.getPasswordHash())) {
            throw new BusinessException(ErrorCode.PASSWORD_MISMATCH);
        }
        subscriptionWithdrawalService.endContractOnWithdrawal(memberId);
        if (subscriptionService.hasActivePaidSubscription(memberId) && !request.isActiveSubscriptionConfirmed()) {
            throw new BusinessException(ErrorCode.ACTIVE_SUBSCRIPTION_NOT_CONFIRMED);
        }

        memberImageService.apply(member, MemberImageType.PROFILE, null, true);
        memberImageService.apply(member, MemberImageType.BACKGROUND, null, true);
        member.withdraw(request.reason());
        memberRepository.saveAndFlush(member);
        pushTokenRepository.deleteAllByMemberId(memberId);

        afterCommit(memberId, member.getWithdrawnAt());
    }

    private void afterCommit(Long memberId, OffsetDateTime withdrawnAt) {
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                try {
                    refreshTokenService.deleteAll(memberId);
                } catch (RuntimeException e) {
                    log.warn("탈퇴 회원 Refresh Token 삭제 실패 memberId={}: {}", memberId, e.toString());
                }
                try {
                    aiMemberEventClient.notifyWithdrawn(memberId, withdrawnAt);
                } catch (RuntimeException e) {
                    // 나중에 다시 보낼 수 있도록 회원 ID와 탈퇴 시각을 남긴다
                    log.warn("AI 서비스 탈퇴 알림 실패 memberId={}, withdrawnAt={}: {}", memberId, withdrawnAt, e.toString());
                }
                try {
                    // 카드별 실패는 안에서 로그로 처리한다. 여기서는 예상 못 한 오류만 막는다
                    subscriptionWithdrawalService.deleteAllCardsAfterWithdrawal(memberId);
                } catch (RuntimeException e) {
                    log.warn("탈퇴 회원 카드 삭제 실패 memberId={}: {}", memberId, e.toString());
                }
            }
        });
    }

    // 자기 닉네임을 그대로 보낸 경우는 위에서 걸러지므로, 여기서는 다른 회원과의 중복만 본다 (탈퇴 회원은 제외)
    // 닉네임이 실제로 바뀔 때만 여기에 들어오므로, 바꾸지 않는 수정 요청은 가드레일 검사를 하지 않는다
    private void changeNickname(Member member, String nickname) {
        // 길이(2~12자)는 DTO가 검사한다. 공백만 있는 닉네임은 길이 검사를 통과하므로 따로 막는다
        if (nickname.isBlank()) {
            throw new BusinessException(ErrorCode.VALIDATION_FAILED, "닉네임은 2~12자로 입력해 주세요.");
        }
        if (memberRepository.existsByNicknameAndStatusNot(nickname, MemberStatus.WITHDRAWN)) {
            throw new BusinessException(ErrorCode.NICKNAME_ALREADY_EXISTS);
        }
        // 형식·중복 검사 뒤에 검사한다. 차단되면 이미지 업로드 전에 끝난다 (S15P31C109-303)
        // 검사 서버 장애·시간 초과는 통과로 처리된다 (AiGuardrailClient)
        if (aiGuardrailClient.isBlocked(nickname)) {
            throw new BusinessException(ErrorCode.NICKNAME_NOT_ALLOWED);
        }
        member.changeNickname(nickname);
    }

    // 미리 검사했어도 동시에 같은 닉네임으로 바꾸면 DB 인덱스에서 막힌다. 그때도 500이 아니라 409로 응답한다
    private void saveMember(Member member) {
        try {
            memberRepository.saveAndFlush(member);
        } catch (DataIntegrityViolationException e) {
            if (String.valueOf(e.getMostSpecificCause().getMessage()).contains(Member.NICKNAME_UNIQUE_INDEX)) {
                throw new BusinessException(ErrorCode.NICKNAME_ALREADY_EXISTS);
            }
            throw e;
        }
    }

    // 토큰은 유효해도 그 사이 탈퇴·이용 제한됐을 수 있다 (Access Token은 만료까지 최대 30분 유효)
    // 판단 기준은 MemberAccessService 한 곳에 있다 (구독 등 다른 기능과 같은 기준)
    private Member findUsableMember(Long memberId) {
        return memberAccessService.getUsableMember(memberId);
    }
}
