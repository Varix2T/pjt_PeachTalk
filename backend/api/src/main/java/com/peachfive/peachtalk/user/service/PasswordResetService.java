package com.peachfive.peachtalk.user.service;

import com.peachfive.peachtalk.common.exception.BusinessException;
import com.peachfive.peachtalk.common.exception.ErrorCode;
import com.peachfive.peachtalk.user.dto.PasswordResetConfirmRequest;
import com.peachfive.peachtalk.user.dto.PasswordResetRequest;
import com.peachfive.peachtalk.user.entity.Member;
import com.peachfive.peachtalk.user.entity.MemberStatus;
import com.peachfive.peachtalk.user.repository.MemberRepository;
import java.util.Optional;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 비밀번호 재설정 (S15P31C109-112). 둘 다 로그인 없이 부른다.
 *
 * AUTH-8 코드 요청: 이메일을 받아 6자리 인증 코드를 메일로 보낸다
 *   1. 요청 제한 (60초 1번·하루 5번) → 넘으면 429. 가입 여부를 보기 전에 확인한다
 *   2. 회원 조회. 가입되지 않았거나 탈퇴·이용 제한이면 코드를 만들지 않고 메일도 보내지 않는다
 *   3. 코드를 만들어 Redis에 저장하고 메일은 응답 뒤 보낸다
 *   어느 경우든 응답은 같다 (204, 본문 없음). 계정이 있는지 드러나지 않게
 *
 * AUTH-9 비밀번호 재설정: 이메일·코드·새 비밀번호를 받아 비밀번호를 바꾼다
 *   1. 코드 확인 (맞으면 바로 지워져 다시 쓸 수 없다). 틀림·만료·이미 씀·5번 틀림 → 400 INVALID_RESET_CODE
 *   2. 회원 조회. 코드를 받은 뒤 탈퇴·이용 제한됐으면 같은 400 (계정 상태를 따로 알려 주지 않는다)
 *   3. 비밀번호 변경 + 그 회원의 모든 기기 Refresh Token 삭제 → 다른 기기도 다시 로그인해야 한다
 *   토큰 삭제는 커밋 전에 한다. 삭제가 실패하면(Redis 장애) 비밀번호 변경도 롤백되어 503이 된다
 *   (탈퇴와 달리 커밋 후로 미루지 않는 이유: 비밀번호를 바꿨는데 예전 토큰이 남는 일이 없게)
 *   이미 발급된 Access Token은 만료(최대 30분)까지 남는다
 */
@Service
public class PasswordResetService {

    private final MemberRepository memberRepository;
    private final PasswordResetCodeService codeService;
    private final PasswordResetMailSender mailSender;
    private final PasswordEncoder passwordEncoder;
    private final RefreshTokenService refreshTokenService;

    public PasswordResetService(MemberRepository memberRepository,
                                PasswordResetCodeService codeService,
                                PasswordResetMailSender mailSender,
                                PasswordEncoder passwordEncoder,
                                RefreshTokenService refreshTokenService) {
        this.memberRepository = memberRepository;
        this.codeService = codeService;
        this.mailSender = mailSender;
        this.passwordEncoder = passwordEncoder;
        this.refreshTokenService = refreshTokenService;
    }

    @Transactional(readOnly = true)
    public void requestCode(PasswordResetRequest request) {
        String email = request.email();
        codeService.acquireRequestSlot(email);

        Optional<Member> member = findUsableMember(email);
        if (member.isEmpty()) {
            return;
        }
        String code = codeService.issue(email);
        // 받는 주소는 입력값이 아니라 가입할 때 저장한 주소 (대소문자만 다르게 입력해도 원래 주소로 간다)
        mailSender.sendCodeLater(member.get().getId(), member.get().getEmail(), code);
    }

    @Transactional
    public void resetPassword(PasswordResetConfirmRequest request) {
        codeService.verifyAndConsume(request.email(), request.code());

        Member member = findUsableMember(request.email())
                .orElseThrow(() -> new BusinessException(ErrorCode.INVALID_RESET_CODE));
        member.changePassword(passwordEncoder.encode(request.newPassword()));
        memberRepository.saveAndFlush(member);
        refreshTokenService.deleteAll(member.getId());
    }

    // 탈퇴·이용 제한이 아닌 회원 (이메일 대소문자는 구분하지 않는다)
    private Optional<Member> findUsableMember(String email) {
        return memberRepository.findByEmailIgnoreCaseAndStatusNot(email, MemberStatus.WITHDRAWN)
                .filter(found -> !found.isSuspended());
    }
}
