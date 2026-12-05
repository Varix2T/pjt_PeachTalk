package com.peachfive.peachtalk.subscription.service;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

// 정기결제 자동 갱신 스케줄러 (S15P31C109-226)
// 정해진 주기마다 SubscriptionRenewalService에 "기간이 끝난 계약 처리"를 맡기기만 한다. 처리 내용은 서비스에 있다
// - 계약마다 예약을 걸지 않고 주기마다 DB를 훑는다: 서버가 꺼져 있던 동안 끝난 계약도 다음 실행 때 처리된다
// - fixedDelay: 이전 실행이 끝난 뒤부터 다음 실행까지 기다린다 → 같은 작업이 겹쳐 돌지 않는다
// - 서버가 여러 대가 되면 서버마다 돌게 된다. 이중 결제는 회원 잠금·회차별 UNIQUE로 막히지만 그때는 ShedLock 추가를 검토한다
// peachtalk.renewal.enabled=false면 등록되지 않는다 (테스트는 서비스를 직접 부른다)
@Component
@ConditionalOnProperty(name = "peachtalk.renewal.enabled", havingValue = "true")
public class SubscriptionRenewalScheduler {

    private final SubscriptionRenewalService subscriptionRenewalService;

    public SubscriptionRenewalScheduler(SubscriptionRenewalService subscriptionRenewalService) {
        this.subscriptionRenewalService = subscriptionRenewalService;
    }

    @Scheduled(fixedDelayString = "${peachtalk.renewal.fixed-delay}",
               initialDelayString = "${peachtalk.renewal.initial-delay}")
    public void run() {
        subscriptionRenewalService.renewDueContracts();
    }
}
