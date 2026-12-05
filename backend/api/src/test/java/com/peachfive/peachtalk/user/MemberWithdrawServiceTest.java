package com.peachfive.peachtalk.user;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;

import com.peachfive.peachtalk.common.exception.BusinessException;
import com.peachfive.peachtalk.common.exception.ErrorCode;
import com.peachfive.peachtalk.common.storage.FakeImageStorage;
import com.peachfive.peachtalk.common.storage.ImageFileValidator;
import com.peachfive.peachtalk.subscription.entity.Payment;
import com.peachfive.peachtalk.subscription.entity.Subscription;
import com.peachfive.peachtalk.subscription.repository.PaymentRepository;
import com.peachfive.peachtalk.subscription.repository.SubscriptionRepository;
import com.peachfive.peachtalk.user.dto.WithdrawMemberRequest;
import com.peachfive.peachtalk.user.entity.Member;
import com.peachfive.peachtalk.user.entity.MemberImageType;
import com.peachfive.peachtalk.user.entity.MemberStatus;
import com.peachfive.peachtalk.user.entity.PushPlatform;
import com.peachfive.peachtalk.user.entity.PushToken;
import com.peachfive.peachtalk.user.repository.MemberRepository;
import com.peachfive.peachtalk.user.repository.PushTokenRepository;
import com.peachfive.peachtalk.user.service.FakeAiMemberEventClient;
import com.peachfive.peachtalk.user.service.MemberService;
import com.peachfive.peachtalk.user.service.RefreshTokenService;
import jakarta.persistence.EntityManager;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.context.transaction.TestTransaction;
import org.springframework.transaction.annotation.Transactional;

// MemberService.withdraw(): 검사 순서·상태 변경, 커밋 후 정리(이미지·Refresh Token·AI 알림)를 로컬 DB·Redis·가짜 저장소로 확인한다
// @Transactional: 기본은 롤백. 커밋 후 정리를 보는 테스트만 TestTransaction으로 직접 커밋하고 @AfterEach에서 지운다
// AI 알림은 가짜 구현을 감싼(spy) 것이라, 실패 상황을 만들 때만 예외를 던지게 바꾼다
@SpringBootTest
@Transactional
class MemberWithdrawServiceTest {

    private static final String PASSWORD = "peach1234";
    private static final byte[] PNG = {(byte) 0x89, 'P', 'N', 'G', '\r', '\n', 0x1A, '\n', 1, 2, 3};

    @Autowired private MemberService memberService;
    @Autowired private MemberRepository memberRepository;
    @Autowired private SubscriptionRepository subscriptionRepository;
    @Autowired private PaymentRepository paymentRepository;
    @Autowired private PushTokenRepository pushTokenRepository;
    @Autowired private PasswordEncoder passwordEncoder;
    @Autowired private RefreshTokenService refreshTokenService;
    @Autowired private StringRedisTemplate redisTemplate;
    @Autowired private FakeImageStorage imageStorage;
    @Autowired private JdbcTemplate jdbcTemplate;
    @Autowired private EntityManager entityManager;
    @MockitoSpyBean private FakeAiMemberEventClient aiMemberEventClient;

    private Member member;
    private boolean committed;

    @BeforeEach
    void createMember() {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        member = memberRepository.saveAndFlush(new Member("withdraw-" + suffix + "@example.com",
                passwordEncoder.encode(PASSWORD), "w" + suffix, LocalDate.of(2001, 3, 14), null));
        subscriptionRepository.saveAndFlush(Subscription.free(member.getId()));
    }

    // 직접 커밋한 테스트는 롤백되지 않으므로 만든 데이터를 지운다 (FK 순서: 구독 → 결제 → 회원)
    // Redis Refresh Token은 탈퇴가 실패한 테스트에 남을 수 있어 항상 지운다
    @AfterEach
    void cleanUp() {
        refreshTokenService.deleteAll(member.getId());
        if (committed) {
            jdbcTemplate.update("DELETE FROM subscriptions WHERE member_id = ?", member.getId());
            jdbcTemplate.update("DELETE FROM payments WHERE member_id = ?", member.getId());
            jdbcTemplate.update("DELETE FROM members WHERE id = ?", member.getId());
        }
    }

    // ===== 도우미 =====

    private static WithdrawMemberRequest request(String password, Boolean confirm) {
        return new WithdrawMemberRequest(password, confirm, "서비스를 잘 쓰지 않아요");
    }

    private Member reload() {
        entityManager.clear();
        return memberRepository.findById(member.getId()).orElseThrow();
    }

    // Member에 이용 제한 메서드가 아직 없어(관리자 기능에서 추가) SQL로 바꾼다
    private void changeStatus(String sql) {
        jdbcTemplate.update(sql, member.getId());
        entityManager.clear();
    }

    private void givenPaidSubscription() {
        OffsetDateTime now = OffsetDateTime.now();
        Payment payment = paymentRepository.saveAndFlush(
                new Payment(member.getId(), "order-" + UUID.randomUUID(), "TOSS", "PRO", 4900));
        subscriptionRepository.saveAndFlush(Subscription.paid(member.getId(), "PRO",
                payment.getId(), now.minusDays(1), now.plusDays(29)));
    }

    // 가짜 저장소에 파일을 올리고 회원에 키를 저장한다
    private String givenImage(MemberImageType type) {
        String key = type.newKey(member.getId(), "png");
        imageStorage.upload(key, ImageFileValidator.validate(PNG));
        member.changeImageKey(type, key);
        member = memberRepository.saveAndFlush(member);
        return key;
    }

    private boolean hasRefreshToken(String tokenId) {
        return Boolean.TRUE.equals(redisTemplate.hasKey("refresh:" + member.getId() + ":" + tokenId));
    }

    private void commit() {
        committed = true;
        TestTransaction.flagForCommit();
        TestTransaction.end();
    }

    private static void assertErrorCode(Runnable action, ErrorCode expected) {
        assertThatThrownBy(action::run).isInstanceOfSatisfying(BusinessException.class,
                e -> assertThat(e.getErrorCode()).isEqualTo(expected));
    }

    // ===== 성공 =====

    @Test
    void freeMember_withdraws_withoutSubscriptionConfirm() {
        memberService.withdraw(member.getId(), request(PASSWORD, null));

        Member withdrawn = reload();
        assertThat(withdrawn.getStatus()).isEqualTo(MemberStatus.WITHDRAWN);
        assertThat(withdrawn.getWithdrawnAt()).isNotNull();
        assertThat(withdrawn.getWithdrawalReason()).isEqualTo("서비스를 잘 쓰지 않아요");
    }

    @Test
    void suspendedMember_canWithdraw() {
        changeStatus("UPDATE members SET status = 'SUSPENDED' WHERE id = ?");

        memberService.withdraw(member.getId(), request(PASSWORD, null));

        assertThat(reload().isWithdrawn()).isTrue();
    }

    @Test
    void paidMember_withConfirm_withdraws() {
        givenPaidSubscription();

        memberService.withdraw(member.getId(), request(PASSWORD, true));

        assertThat(reload().isWithdrawn()).isTrue();
    }

    @Test
    void withdraw_clearsImageKeys() {
        givenImage(MemberImageType.PROFILE);
        givenImage(MemberImageType.BACKGROUND);

        memberService.withdraw(member.getId(), request(PASSWORD, null));

        Member withdrawn = reload();
        assertThat(withdrawn.getProfileImageKey()).isNull();
        assertThat(withdrawn.getBackgroundImageKey()).isNull();
    }

    @Test
    void withdraw_deletesPushTokens() {
        // 탈퇴한 회원의 기기에는 더 이상 푸시가 가지 않아야 한다 (S15P31C109-280)
        pushTokenRepository.saveAndFlush(new PushToken(member.getId(), "fcm:" + UUID.randomUUID(), PushPlatform.ANDROID));
        pushTokenRepository.saveAndFlush(new PushToken(member.getId(), "fcm:" + UUID.randomUUID(), PushPlatform.IOS));

        memberService.withdraw(member.getId(), request(PASSWORD, null));

        entityManager.flush();
        entityManager.clear();
        assertThat(pushTokenRepository.findAllByMemberId(member.getId())).isEmpty();
    }

    @Test
    void withdrawRejected_keepsPushTokens() {
        // 유료 구독 미확인(409)으로 끝나면 토큰 삭제도 같이 롤백된다
        givenPaidSubscription();
        pushTokenRepository.saveAndFlush(new PushToken(member.getId(), "fcm:" + UUID.randomUUID(), PushPlatform.ANDROID));

        assertErrorCode(() -> memberService.withdraw(member.getId(), request(PASSWORD, null)),
                ErrorCode.ACTIVE_SUBSCRIPTION_NOT_CONFIRMED);

        assertThat(pushTokenRepository.findAllByMemberId(member.getId())).hasSize(1);
    }

    // ===== 실패 (회원 상태는 그대로) =====

    @Test
    void wrongPassword_returns_PASSWORD_MISMATCH() {
        assertErrorCode(() -> memberService.withdraw(member.getId(), request("wrong-password", null)),
                ErrorCode.PASSWORD_MISMATCH);
        assertThat(reload().getStatus()).isEqualTo(MemberStatus.ACTIVE);
    }

    @Test
    void paidMember_withoutConfirm_returns_409() {
        givenPaidSubscription();

        assertErrorCode(() -> memberService.withdraw(member.getId(), request(PASSWORD, null)),
                ErrorCode.ACTIVE_SUBSCRIPTION_NOT_CONFIRMED);
        assertErrorCode(() -> memberService.withdraw(member.getId(), request(PASSWORD, false)),
                ErrorCode.ACTIVE_SUBSCRIPTION_NOT_CONFIRMED);
        assertThat(reload().getStatus()).isEqualTo(MemberStatus.ACTIVE);
    }

    @Test
    void paidMember_wrongPassword_returns_PASSWORD_MISMATCH_beforeSubscriptionCheck() {
        // 본인 확인 전에는 구독 여부를 알려 주지 않는다
        givenPaidSubscription();

        assertErrorCode(() -> memberService.withdraw(member.getId(), request("wrong-password", null)),
                ErrorCode.PASSWORD_MISMATCH);
    }

    @Test
    void alreadyWithdrawnMember_returns_401() {
        changeStatus("UPDATE members SET status = 'WITHDRAWN', withdrawn_at = now() WHERE id = ?");

        assertErrorCode(() -> memberService.withdraw(member.getId(), request(PASSWORD, null)),
                ErrorCode.UNAUTHORIZED);
    }

    @Test
    void missingMember_returns_401() {
        assertErrorCode(() -> memberService.withdraw(Long.MAX_VALUE, request(PASSWORD, null)),
                ErrorCode.UNAUTHORIZED);
    }

    // ===== 커밋 후 정리 =====

    @Test
    void afterCommit_deletesImagesAndRefreshTokens_andNotifiesAi() {
        String profileKey = givenImage(MemberImageType.PROFILE);
        String backgroundKey = givenImage(MemberImageType.BACKGROUND);
        refreshTokenService.save(member.getId(), "phone");
        refreshTokenService.save(member.getId(), "tablet");

        memberService.withdraw(member.getId(), request(PASSWORD, null));
        // 커밋 전에는 아무것도 지우지 않는다
        assertThat(imageStorage.contains(profileKey)).isTrue();
        assertThat(hasRefreshToken("phone")).isTrue();
        assertThat(aiMemberEventClient.wasNotifiedWithdrawn(member.getId())).isFalse();
        commit();

        assertThat(imageStorage.contains(profileKey)).isFalse();
        assertThat(imageStorage.contains(backgroundKey)).isFalse();
        assertThat(hasRefreshToken("phone")).isFalse();
        assertThat(hasRefreshToken("tablet")).isFalse();
        // 알림의 탈퇴 시각은 DB에 저장된 탈퇴 시각과 같다
        OffsetDateTime withdrawnAt = memberRepository.findById(member.getId()).orElseThrow().getWithdrawnAt();
        assertThat(aiMemberEventClient.withdrawalNotices())
                .anySatisfy(notice -> {
                    assertThat(notice.memberId()).isEqualTo(member.getId());
                    assertThat(notice.withdrawnAt().toInstant()).isEqualTo(withdrawnAt.toInstant());
                });
    }

    @Test
    void rolledBack_keepsImagesAndRefreshTokens_andDoesNotNotifyAi() {
        String profileKey = givenImage(MemberImageType.PROFILE);
        refreshTokenService.save(member.getId(), "phone");

        memberService.withdraw(member.getId(), request(PASSWORD, null));
        TestTransaction.flagForRollback();
        TestTransaction.end();

        assertThat(imageStorage.contains(profileKey)).isTrue();
        assertThat(hasRefreshToken("phone")).isTrue();
        assertThat(aiMemberEventClient.wasNotifiedWithdrawn(member.getId())).isFalse();
    }

    @Test
    void aiNotifyFails_withdrawalStillCommitted_andTokensDeleted() {
        refreshTokenService.save(member.getId(), "phone");
        doThrow(new IllegalStateException("FastAPI 연결 실패"))
                .when(aiMemberEventClient).notifyWithdrawn(eq(member.getId()), any());

        memberService.withdraw(member.getId(), request(PASSWORD, null));
        commit();

        assertThat(memberRepository.findById(member.getId()).orElseThrow().isWithdrawn()).isTrue();
        assertThat(hasRefreshToken("phone")).isFalse();
    }
}
