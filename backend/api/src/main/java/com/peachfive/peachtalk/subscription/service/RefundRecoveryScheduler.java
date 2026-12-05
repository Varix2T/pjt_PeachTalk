package com.peachfive.peachtalk.subscription.service;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

// 처리 중으로 남은 환불 복구 스케줄러 (S15P31C109-386)
// 정해진 주기마다 RefundRecoveryService에 "오래된 REQUESTED 환불 확인"을 맡기기만 한다. 처리 내용은 서비스에 있다
// - 자동 갱신·첫 결제 복구 스케줄러와 따로 둔다: 한쪽이 느려도 다른 쪽을 기다리지 않는다
//   (주기 작업 스레드 풀 spring.task.scheduling.pool.size=4)
// - fixedDelay: 이전 실행이 끝난 뒤부터 다음 실행까지 기다린다 → 같은 작업이 겹쳐 돌지 않는다
// - 서버가 여러 대가 되면 서버마다 돌게 된다. 같은 환불을 두 번 반영하지는 않지만(멱등키·환불 행 잠금) 그때는 ShedLock 추가를 검토한다
// peachtalk.refund-recovery.enabled=false면 등록되지 않는다 (테스트는 서비스를 직접 부른다)
@Component
@ConditionalOnProperty(name = "peachtalk.refund-recovery.enabled", havingValue = "true")
public class RefundRecoveryScheduler {

    private final RefundRecoveryService refundRecoveryService;

    public RefundRecoveryScheduler(RefundRecoveryService refundRecoveryService) {
        this.refundRecoveryService = refundRecoveryService;
    }

    @Scheduled(fixedDelayString = "${peachtalk.refund-recovery.fixed-delay}",
               initialDelayString = "${peachtalk.refund-recovery.initial-delay}")
    public void run() {
        refundRecoveryService.recoverStaleRefunds();
    }
}
