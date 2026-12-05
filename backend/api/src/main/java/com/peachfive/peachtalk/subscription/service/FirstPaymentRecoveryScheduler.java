package com.peachfive.peachtalk.subscription.service;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

// 첫 결제 결과 복구 스케줄러 (S15P31C109-233)
// 정해진 주기마다 FirstPaymentRecoveryService에 "오래된 READY 첫 결제 확인"을 맡기기만 한다. 처리 내용은 서비스에 있다
// - 자동 갱신 스케줄러와 따로 둔다: 주기가 다르고(갱신 30분, 복구 10분), 한쪽이 느려도 다른 쪽을 기다리지 않는다
//   (주기 작업 스레드 풀 spring.task.scheduling.pool.size=4)
// - fixedDelay: 이전 실행이 끝난 뒤부터 다음 실행까지 기다린다 → 같은 작업이 겹쳐 돌지 않는다
// - 서버가 여러 대가 되면 서버마다 돌게 된다. 같은 결제를 두 번 반영하지는 않지만(회원 잠금·READY 확인) 그때는 ShedLock 추가를 검토한다
// peachtalk.first-payment-recovery.enabled=false면 등록되지 않는다 (테스트는 서비스를 직접 부른다)
@Component
@ConditionalOnProperty(name = "peachtalk.first-payment-recovery.enabled", havingValue = "true")
public class FirstPaymentRecoveryScheduler {

    private final FirstPaymentRecoveryService firstPaymentRecoveryService;

    public FirstPaymentRecoveryScheduler(FirstPaymentRecoveryService firstPaymentRecoveryService) {
        this.firstPaymentRecoveryService = firstPaymentRecoveryService;
    }

    @Scheduled(fixedDelayString = "${peachtalk.first-payment-recovery.fixed-delay}",
               initialDelayString = "${peachtalk.first-payment-recovery.initial-delay}")
    public void run() {
        firstPaymentRecoveryService.recoverStalePayments();
    }
}
