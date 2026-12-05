package com.peachfive.peachtalk.subscription.service;

import com.peachfive.peachtalk.common.config.ClockConfig;
import com.peachfive.peachtalk.subscription.dto.MySubscriptionResponse;
import com.peachfive.peachtalk.subscription.entity.AutoRenewal;
import com.peachfive.peachtalk.subscription.entity.AutoRenewalStatus;
import com.peachfive.peachtalk.subscription.entity.Subscription;
import com.peachfive.peachtalk.subscription.repository.AutoRenewalRepository;
import com.peachfive.peachtalk.subscription.repository.BillingKeyRepository;
import com.peachfive.peachtalk.subscription.repository.SubscriptionRepository;
import java.time.Clock;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.Optional;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

// 구독 조회의 입구. 회원 쪽(user)도 여기로 구독 정보를 얻는다 (user → subscription 한 방향)
@Service
@Transactional(readOnly = true)
public class SubscriptionService {

    private final SubscriptionRepository subscriptionRepository;
    private final AutoRenewalRepository autoRenewalRepository;
    private final BillingKeyRepository billingKeyRepository;
    private final Clock clock;
    private final Duration renewalGracePeriod;

    public SubscriptionService(SubscriptionRepository subscriptionRepository,
                               AutoRenewalRepository autoRenewalRepository,
                               BillingKeyRepository billingKeyRepository,
                               Clock clock,
                               @Value("${peachtalk.renewal.grace-period}") Duration renewalGracePeriod) {
        this.subscriptionRepository = subscriptionRepository;
        this.autoRenewalRepository = autoRenewalRepository;
        this.billingKeyRepository = billingKeyRepository;
        this.clock = clock;
        this.renewalGracePeriod = renewalGracePeriod;
    }

    // 지금 적용하는 플랜. 아래 순서로 정한다 (조회할 때 판단하므로 만료 처리 배치가 없다)
    //  1. 만료 전 유료 이용 기간이 있으면 그 플랜
    //  2. 갱신 대기 중이면 유예 기간 동안 계약의 유료 플랜 (S15P31C109-299)
    //     기간 끝(KST 0시)과 갱신 스케줄러 실행 사이에 유료 회원이 FREE 한도를 받지 않게 한다
    //  3. 그 밖에는 FREE
    public String getCurrentPlanCode(Long memberId) {
        OffsetDateTime now = OffsetDateTime.now(clock);
        return findCurrentPaidPeriod(memberId, now)
                .map(Subscription::getPlanCode)
                .or(() -> autoRenewalRepository.findLiveByMemberId(memberId)
                        .filter(contract -> isInRenewalGrace(contract, now))
                        .map(AutoRenewal::getPlanCode))
                .orElse(Subscription.FREE_PLAN_CODE);
    }

    // 유료 플랜을 쓰고 있는지 (회원 탈퇴 전 구독 확인용). 판단 기준은 getCurrentPlanCode와 같다
    public boolean hasActivePaidSubscription(Long memberId) {
        return !Subscription.FREE_PLAN_CODE.equals(getCurrentPlanCode(memberId));
    }

    // SUB-2 내 구독 조회
    // 이용 기간(planCode·startedAt·expiresAt)과 자동 갱신 계약(status·autoRenew·nextBillingAt·card)을 따로 읽어 합친다
    // 갱신 대기 중이면 renewalPending=true, 기간은 방금 끝난 기간을 보여 준다
    // planCode는 유예 기간 안이면 계약의 유료 플랜, 유예가 지나면 FREE (getCurrentPlanCode와 같은 기준)
    public MySubscriptionResponse getMySubscription(Long memberId) {
        OffsetDateTime now = OffsetDateTime.now(clock);
        Optional<Subscription> current = findCurrentPaidPeriod(memberId, now);
        Optional<AutoRenewal> contract = autoRenewalRepository.findLiveByMemberId(memberId);

        boolean renewalPending = current.isEmpty() && contract.filter(c -> isRenewalPending(c, now)).isPresent();
        Optional<Subscription> period = renewalPending
                ? subscriptionRepository.findFirstByMemberIdAndPlanCodeNotOrderByExpiresAtDesc(
                        memberId, Subscription.FREE_PLAN_CODE)
                : current;

        String planCode = current.map(Subscription::getPlanCode)
                .or(() -> contract.filter(c -> isInRenewalGrace(c, now)).map(AutoRenewal::getPlanCode))
                .orElse(Subscription.FREE_PLAN_CODE);
        OffsetDateTime startedAt = period.map(Subscription::getStartedAt).orElse(null);
        OffsetDateTime expiresAt = period.map(Subscription::getExpiresAt).orElse(null);

        boolean autoRenew = contract.map(c -> c.getStatus() == AutoRenewalStatus.ACTIVE).orElse(false);
        String status = contract.map(c -> c.getStatus().name()).orElse(null);
        // 해지 예약이면 다음 결제가 없다
        OffsetDateTime nextBillingAt = autoRenew ? contract.get().getCurrentPeriodEnd() : null;
        MySubscriptionResponse.Card card = contract
                .map(AutoRenewal::getBillingKeyId)
                .flatMap(billingKeyRepository::findById)
                .map(key -> new MySubscriptionResponse.Card(key.getId(), key.getCardCompany(), key.getCardMaskedNumber()))
                .orElse(null);

        return new MySubscriptionResponse(planCode, status, kst(startedAt), kst(expiresAt), autoRenew,
                kst(nextBillingAt), card, renewalPending);
    }

    // 갱신 대기: 자동 갱신 계약(ACTIVE)의 기간이 끝났는데 스케줄러가 아직 갱신을 반영하지 않음
    // 갱신 스케줄러가 처리 대상을 고르는 기준(AutoRenewalRepository.findDueIds: 기간 끝 <= now)과 같다
    // 해지 예약(CANCEL_SCHEDULED)은 갱신하지 않으므로 대기가 아니다
    private static boolean isRenewalPending(AutoRenewal contract, OffsetDateTime now) {
        return contract.getStatus() == AutoRenewalStatus.ACTIVE && !contract.getCurrentPeriodEnd().isAfter(now);
    }

    // 갱신 대기이면서 기간 끝 후 유예 기간(peachtalk.renewal.grace-period, 기본 24시간) 안
    // 유예가 지나면 갱신이 아직 안 끝났어도 FREE로 본다 (토스 장애가 길어질 때 결제 없이 유료 플랜을 계속 쓰지 않게)
    private boolean isInRenewalGrace(AutoRenewal contract, OffsetDateTime now) {
        return isRenewalPending(contract, now)
                && now.isBefore(contract.getCurrentPeriodEnd().plus(renewalGracePeriod));
    }

    // 앱에 내보내는 시각은 한국 시간(+09:00)으로 맞춘다 (회원 API와 같음). DB에서 읽은 값은 UTC로 올 수 있다
    private static OffsetDateTime kst(OffsetDateTime time) {
        return time == null ? null : time.atZoneSameInstant(ClockConfig.KST).toOffsetDateTime();
    }

    // 회원가입 시 Free 구독 부여. 가입 트랜잭션 안에서 호출되므로 실패하면 가입 전체가 롤백된다
    // 회원당 Free는 하나 (DB 제약 ux_subscriptions_free_per_member)
    @Transactional
    public void grantFreePlan(Long memberId) {
        subscriptionRepository.save(Subscription.free(memberId));
    }

    // 지금 쓰고 있는 유료 이용 기간 (만료 전, 가장 늦게 끝나는 것)
    private Optional<Subscription> findCurrentPaidPeriod(Long memberId, OffsetDateTime now) {
        return subscriptionRepository.findFirstByMemberIdAndPlanCodeNotAndExpiresAtAfterOrderByExpiresAtDesc(
                memberId, Subscription.FREE_PLAN_CODE, now);
    }
}
