package com.peachfive.peachtalk.user.service;

import com.peachfive.peachtalk.common.exception.BusinessException;
import com.peachfive.peachtalk.common.exception.ErrorCode;
import com.peachfive.peachtalk.common.security.IssuedRefreshToken;
import com.peachfive.peachtalk.common.security.JwtProvider;
import com.peachfive.peachtalk.common.security.RefreshTokenClaims;
import com.peachfive.peachtalk.common.storage.ImageFile;
import com.peachfive.peachtalk.subscription.service.SubscriptionService;
import com.peachfive.peachtalk.user.dto.AgreementRequest;
import com.peachfive.peachtalk.user.dto.LoginRequest;
import com.peachfive.peachtalk.user.dto.LoginResponse;
import com.peachfive.peachtalk.user.dto.LogoutRequest;
import com.peachfive.peachtalk.user.dto.ReissueRequest;
import com.peachfive.peachtalk.user.dto.SignupRequest;
import com.peachfive.peachtalk.user.dto.SignupResponse;
import com.peachfive.peachtalk.user.dto.TokenResponse;
import com.peachfive.peachtalk.user.entity.Member;
import com.peachfive.peachtalk.user.entity.MemberConsent;
import com.peachfive.peachtalk.user.entity.MemberImageType;
import com.peachfive.peachtalk.user.entity.MemberStatus;
import com.peachfive.peachtalk.user.entity.TermsType;
import com.peachfive.peachtalk.user.repository.MemberConsentRepository;
import com.peachfive.peachtalk.user.repository.MemberRepository;
import io.jsonwebtoken.JwtException;
import java.time.LocalDate;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

// 회원가입·로그인·토큰 재발급·로그아웃
@Service
public class AuthService {

    // 가입 시 반드시 동의해야 하는 약관
    private static final Set<TermsType> REQUIRED_TERMS =
            EnumSet.of(TermsType.TERMS_OF_SERVICE, TermsType.PRIVACY_POLICY);

    // DB 제약 ck_members_birthday와 같은 하한
    private static final LocalDate MIN_BIRTHDAY = LocalDate.of(1900, 1, 1);

    private final MemberRepository memberRepository;
    private final MemberConsentRepository memberConsentRepository;
    private final PasswordEncoder passwordEncoder;
    private final JwtProvider jwtProvider;
    private final RefreshTokenService refreshTokenService;
    private final SubscriptionService subscriptionService;
    private final MemberImageService memberImageService;
    private final AiGuardrailClient aiGuardrailClient;

    public AuthService(MemberRepository memberRepository, MemberConsentRepository memberConsentRepository,
                       PasswordEncoder passwordEncoder, JwtProvider jwtProvider,
                       RefreshTokenService refreshTokenService, SubscriptionService subscriptionService,
                       MemberImageService memberImageService, AiGuardrailClient aiGuardrailClient) {
        this.memberRepository = memberRepository;
        this.memberConsentRepository = memberConsentRepository;
        this.passwordEncoder = passwordEncoder;
        this.jwtProvider = jwtProvider;
        this.refreshTokenService = refreshTokenService;
        this.subscriptionService = subscriptionService;
        this.memberImageService = memberImageService;
        this.aiGuardrailClient = aiGuardrailClient;
    }

    // 회원가입: 회원·약관 동의·Free 구독·이미지(선택)를 한 트랜잭션에 저장하고 바로 로그인 상태로 만든다
    // 중간에 실패하면 전부 롤백되어 반쯤 만들어진 계정이 남지 않는다 (올린 이미지도 지운다, MemberImageService)
    @Transactional
    public SignupResponse signup(SignupRequest request, MultipartFile profileImage, MultipartFile backgroundImage) {
        Map<TermsType, AgreementRequest> agreed = requireAgreements(request.agreements());
        if (request.birthday().isBefore(MIN_BIRTHDAY)) {
            throw new BusinessException(ErrorCode.VALIDATION_FAILED, "생일을 다시 확인해 주세요.");
        }
        // 이미지는 회원을 저장하기 전에 검사만 하고, 회원 ID가 생긴 뒤 올린다 (키에 회원 ID가 들어간다)
        ImageFile newProfile = memberImageService.validate(profileImage);
        ImageFile newBackground = memberImageService.validate(backgroundImage);
        // 이메일·닉네임 중복은 별도 확인 API 없이 가입 처리 안에서 검사한다 (탈퇴 회원은 제외)
        if (memberRepository.existsByEmailIgnoreCaseAndStatusNot(request.email(), MemberStatus.WITHDRAWN)) {
            throw new BusinessException(ErrorCode.EMAIL_ALREADY_EXISTS);
        }
        if (memberRepository.existsByNicknameAndStatusNot(request.nickname(), MemberStatus.WITHDRAWN)) {
            throw new BusinessException(ErrorCode.NICKNAME_ALREADY_EXISTS);
        }
        // 닉네임은 채팅 프롬프트에 들어간다. 형식·중복 검사를 통과한 뒤에만 검사해 GMS 호출을 줄인다 (S15P31C109-303)
        // 검사 서버 장애·시간 초과는 통과로 처리된다 (AiGuardrailClient)
        if (aiGuardrailClient.isBlocked(request.nickname())) {
            throw new BusinessException(ErrorCode.NICKNAME_NOT_ALLOWED);
        }

        Member member = saveMember(new Member(request.email(), passwordEncoder.encode(request.password()),
                request.nickname(), request.birthday(), request.statusMessage()));
        // 약관 버전은 앱이 보낸 값을 그대로 저장한다
        agreed.values().forEach(agreement -> memberConsentRepository.save(
                new MemberConsent(member.getId(), agreement.termsType(), agreement.version())));
        subscriptionService.grantFreePlan(member.getId());
        // 키는 커밋할 때 DB에 반영된다 (JPA 변경 감지)
        memberImageService.apply(member, MemberImageType.PROFILE, newProfile, false);
        memberImageService.apply(member, MemberImageType.BACKGROUND, newBackground, false);

        TokenResponse tokens = issueTokens(member);
        String planCode = subscriptionService.getCurrentPlanCode(member.getId());
        return new SignupResponse(memberImageService.toMemberResponse(member, planCode), tokens);
    }

    @Transactional(readOnly = true)
    public LoginResponse login(LoginRequest request) {
        // 이메일이 없을 때와 비밀번호가 틀릴 때 같은 오류로 응답해 계정 존재 여부를 드러내지 않는다
        Member member = memberRepository
                .findByEmailIgnoreCaseAndStatusNot(request.email(), MemberStatus.WITHDRAWN)
                .orElseThrow(() -> new BusinessException(ErrorCode.INVALID_CREDENTIALS));
        if (!passwordEncoder.matches(request.password(), member.getPasswordHash())) {
            throw new BusinessException(ErrorCode.INVALID_CREDENTIALS);
        }
        // 비밀번호가 맞은 뒤에만 정지 여부를 알려 준다
        if (member.isSuspended()) {
            throw new BusinessException(ErrorCode.MEMBER_SUSPENDED);
        }

        TokenResponse tokens = issueTokens(member);
        String planCode = subscriptionService.getCurrentPlanCode(member.getId());
        return new LoginResponse(memberImageService.toSummaryResponse(member, planCode), tokens);
    }

    // 토큰 재발급 (회전 방식): Refresh Token을 한 번 쓰면 버리고, 새 Access·Refresh를 함께 발급한다
    // 아래 경우는 모두 401 INVALID_REFRESH_TOKEN (앱은 다시 로그인)
    //  - 서명 위조·형식 오류·만료·Access Token을 보낸 경우
    //  - Redis에 없는 경우 (이미 사용함·로그아웃함·TTL 만료)
    //  - 회원이 없거나 탈퇴·이용 제한 상태인 경우 → 그 회원의 모든 기기 Refresh Token도 지운다
    @Transactional(readOnly = true)
    public TokenResponse reissue(ReissueRequest request) {
        RefreshTokenClaims claims = parseRefreshToken(request.refreshToken());

        // 한 번만 쓸 수 있게: Redis에서 지우는 데 성공한 요청만 진행한다 (동시에 두 번 와도 하나만 성공)
        if (!refreshTokenService.consume(claims.memberId(), claims.tokenId())) {
            throw new BusinessException(ErrorCode.INVALID_REFRESH_TOKEN);
        }

        Member member = memberRepository.findById(claims.memberId())
                .filter(found -> found.getStatus() == MemberStatus.ACTIVE)
                .orElseThrow(() -> {
                    refreshTokenService.deleteAll(claims.memberId());
                    return new BusinessException(ErrorCode.INVALID_REFRESH_TOKEN);
                });

        return issueTokens(member);
    }

    // 로그아웃: 이 기기의 Refresh Token만 지운다. 다른 기기는 그대로 둔다 (다중 기기, S15P31C109-89)
    // Access Token은 만료(최대 30분)까지 유효하다 (블랙리스트 없음, S15P31C109-89)
    // 아래 경우는 지울 것이 없으므로 아무것도 하지 않고 성공(204)으로 끝낸다
    //  - 위조·형식 오류·만료된 토큰, 이미 로그아웃했거나 재발급에 쓴 토큰 → 이미 쓸 수 없는 상태
    //  - 다른 회원의 토큰 → 남의 기기를 로그아웃시키지 않는다
    public void logout(Long memberId, LogoutRequest request) {
        RefreshTokenClaims claims;
        try {
            claims = jwtProvider.parseRefreshToken(request.refreshToken());
        } catch (JwtException | IllegalArgumentException e) {
            return;
        }
        if (!claims.memberId().equals(memberId)) {
            return;
        }
        refreshTokenService.delete(memberId, claims.tokenId());
    }

    // 서명·발급자·만료·종류(refresh)를 확인한다. 실패 사유는 앱에 구분해 알려 주지 않는다 (모두 다시 로그인)
    private RefreshTokenClaims parseRefreshToken(String refreshToken) {
        try {
            return jwtProvider.parseRefreshToken(refreshToken);
        } catch (JwtException | IllegalArgumentException e) {
            throw new BusinessException(ErrorCode.INVALID_REFRESH_TOKEN);
        }
    }

    // 동의한 약관을 종류별로 하나씩 모은다. 필수 약관이 하나라도 빠지면 400
    private Map<TermsType, AgreementRequest> requireAgreements(List<AgreementRequest> agreements) {
        Map<TermsType, AgreementRequest> agreed = new LinkedHashMap<>();
        for (AgreementRequest agreement : agreements) {
            if (agreement != null && agreement.agreed()) {
                agreed.putIfAbsent(agreement.termsType(), agreement);   // 같은 종류가 두 번 오면 첫 번째만
            }
        }
        if (!agreed.keySet().containsAll(REQUIRED_TERMS)) {
            throw new BusinessException(ErrorCode.VALIDATION_FAILED, "필수 약관에 모두 동의해 주세요.");
        }
        return agreed;
    }

    // 미리 검사했어도 동시에 같은 이메일·닉네임으로 가입하면 DB 인덱스에서 막힌다. 그때도 500이 아니라 409로 응답한다
    private Member saveMember(Member member) {
        try {
            return memberRepository.saveAndFlush(member);
        } catch (DataIntegrityViolationException e) {
            String cause = String.valueOf(e.getMostSpecificCause().getMessage());
            if (cause.contains(Member.EMAIL_UNIQUE_INDEX)) {
                throw new BusinessException(ErrorCode.EMAIL_ALREADY_EXISTS);
            }
            if (cause.contains(Member.NICKNAME_UNIQUE_INDEX)) {
                throw new BusinessException(ErrorCode.NICKNAME_ALREADY_EXISTS);
            }
            throw e;
        }
    }

    // Access·Refresh Token을 발급하고 Refresh는 Redis에 저장한다. 로그인·회원가입·재발급이 같이 쓴다
    // 다중 기기: 발급할 때마다 tokenId가 달라 기기별로 따로 저장된다
    TokenResponse issueTokens(Member member) {
        String accessToken = jwtProvider.createAccessToken(member.getId(), member.getRole().name());
        IssuedRefreshToken refreshToken = jwtProvider.createRefreshToken(member.getId());
        refreshTokenService.save(member.getId(), refreshToken.tokenId());
        return TokenResponse.bearer(accessToken, refreshToken.token(),
                jwtProvider.accessTokenExpiresIn(), jwtProvider.refreshTokenExpiresIn());
    }
}
