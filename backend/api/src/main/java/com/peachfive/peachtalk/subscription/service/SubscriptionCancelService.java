package com.peachfive.peachtalk.subscription.service;

import com.peachfive.peachtalk.common.exception.BusinessException;
import com.peachfive.peachtalk.common.exception.ErrorCode;
import com.peachfive.peachtalk.subscription.dto.MySubscriptionResponse;
import com.peachfive.peachtalk.subscription.entity.AutoRenewal;
import com.peachfive.peachtalk.subscription.entity.AutoRenewalStatus;
import com.peachfive.peachtalk.subscription.repository.AutoRenewalRepository;
import com.peachfive.peachtalk.subscription.repository.PaymentCustomerRepository;
import java.time.Clock;
import java.time.OffsetDateTime;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

// SUB-5 구독 해지
// 자동 갱신만 멈추고(CANCEL_SCHEDULED), 이미 결제한 기간은 만료일까지 그대로 쓴다
// 기간이 끝나면 자동 갱신 스케줄러(226)가 결제 없이 계약을 종료(EXPIRED)한다
// 해지 취소·해지 사유는 없고 카드는 지우지 않는다
// 바로 끝내고 남은 기간을 환불받는 즉시 해지는 SUB-6(SubscriptionTerminateService, S15P31C109-385)
// 이용 제한 회원(403) 확인은 컨트롤러에서 MemberAccessChecker로 한다
@Service
public class SubscriptionCancelService {

    private static final Logger log = LoggerFactory.getLogger(SubscriptionCancelService.class);

    private final PaymentCustomerRepository paymentCustomerRepository;
    private final AutoRenewalRepository autoRenewalRepository;
    private final SubscriptionService subscriptionService;
    private final Clock clock;

    public SubscriptionCancelService(PaymentCustomerRepository paymentCustomerRepository,
                                     AutoRenewalRepository autoRenewalRepository,
                                     SubscriptionService subscriptionService,
                                     Clock clock) {
        this.paymentCustomerRepository = paymentCustomerRepository;
        this.autoRenewalRepository = autoRenewalRepository;
        this.subscriptionService = subscriptionService;
        this.clock = clock;
    }

    // 회원 행을 잠그고 처리한다 (구독 시작·카드 삭제와 같은 잠금)
    // → 해지 연타는 두 번째가 409 ALREADY_CANCELED, 구독 시작·갱신과 겹쳐도 하나씩 처리된다
    // 기간은 끝났지만 아직 갱신 전(ACTIVE)인 계약도 해지할 수 있다 → 다음 결제를 막는다
    @Transactional
    public MySubscriptionResponse cancel(Long memberId) {
        // customerKey가 없으면 결제한 적 없는 회원 → 계약도 없다
        // 이 회원의 payment_customers 행을 잠금(paymentCustomerRepository.findByIdForUpdate)
        paymentCustomerRepository.findByIdForUpdate(memberId)
                .orElseThrow(() -> new BusinessException(ErrorCode.NO_PAID_SUBSCRIPTION));

        AutoRenewal contract = autoRenewalRepository.findLiveByMemberId(memberId)
                .orElseThrow(() -> new BusinessException(ErrorCode.NO_PAID_SUBSCRIPTION));
        if (contract.getStatus() == AutoRenewalStatus.CANCEL_SCHEDULED) {
            throw new BusinessException(ErrorCode.ALREADY_CANCELED);
        }

        contract.cancel(OffsetDateTime.now(clock));
        log.info("구독 해지 예약 memberId={} until={}", memberId, contract.getCurrentPeriodEnd());
        return subscriptionService.getMySubscription(memberId);
    }
}
