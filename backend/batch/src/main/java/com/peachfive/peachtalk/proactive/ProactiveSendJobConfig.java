package com.peachfive.peachtalk.proactive;

import com.peachfive.peachtalk.proactive.ProactiveSendService.Outcome;
import com.peachfive.peachtalk.proactive.entity.ProactivePlan;
import com.peachfive.peachtalk.proactive.entity.ProactivePlanStatus;
import com.peachfive.peachtalk.proactive.repository.ProactivePlanRepository;
import java.time.OffsetDateTime;
import java.util.Optional;
import org.springframework.batch.core.job.Job;
import org.springframework.batch.core.job.builder.JobBuilder;
import org.springframework.batch.core.repository.JobRepository;
import org.springframework.batch.core.step.Step;
import org.springframework.batch.core.step.builder.StepBuilder;
import org.springframework.batch.core.step.tasklet.Tasklet;
import org.springframework.batch.infrastructure.repeat.RepeatStatus;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.transaction.PlatformTransactionManager;

/**
 * 발송 잡: 시각이 지난 PLANNED 계획을 하나씩 FastAPI로 만들어 저장한다 (S15P31C109-279).
 * 구조: proactiveSendJob → sendStep(Tasklet)
 *
 * 청크가 아니라 Tasklet인 이유: 계획마다 "잠금 → 외부 호출 → 저장 → finally 해제"가 한 덩어리라 Reader/Processor/Writer로
 * 쪼개면 잠금의 try/finally가 두 조각으로 갈라진다. 청크 1은 청크 모델의 이점(모아서 커밋)이 없으므로 쓰지 않는다.
 * Tasklet은 execute() 호출 1번이 트랜잭션 1개이고, CONTINUABLE을 돌려주면 다시 불린다 → 호출 1번 = 계획 1건 = 커밋 1번.
 * 한계: FastAPI를 기다리는 최대 30초 동안 그 트랜잭션이 DB 커넥션 하나를 잡는다. 계획을 순서대로 처리하니 커넥션 1개뿐이다.
 */
@Configuration
public class ProactiveSendJobConfig {

    @Bean
    Tasklet proactiveSendTasklet(ProactivePlanRepository planRepository, ProactiveSendService sendService) {
        return (contribution, chunkContext) -> {
            Optional<ProactivePlan> due = planRepository.findFirstByStatusAndSendAtLessThanEqualOrderBySendAtAsc(
                    ProactivePlanStatus.PLANNED, OffsetDateTime.now());
            if (due.isEmpty()) {
                return RepeatStatus.FINISHED;
            }
            Outcome outcome = sendService.send(due.get());
            if (outcome == Outcome.DEFERRED) {
                // Roll back this attempt and keep PLANNED. Do not spin on the same
                // row, cancel the plan, or mark this identifying run as completed.
                throw new IllegalStateException("BATCH_PLAN_DEFERRED: wait for the previous Batch lock to expire");
            }
            // 메타 테이블 기록: write = 보낸 수, filter = 건너뛰거나 취소한 수
            if (outcome == Outcome.SENT) {
                contribution.incrementWriteCount(1);
            } else {
                contribution.incrementFilterCount(1);
            }
            return RepeatStatus.CONTINUABLE;
        };
    }

    @Bean
    Step sendStep(JobRepository jobRepository, PlatformTransactionManager transactionManager,
                  Tasklet proactiveSendTasklet) {
        return new StepBuilder("sendStep", jobRepository)
                .tasklet(proactiveSendTasklet, transactionManager)
                .build();
    }

    @Bean
    Job proactiveSendJob(JobRepository jobRepository, Step sendStep) {
        return new JobBuilder("proactiveSendJob", jobRepository)
                .start(sendStep)
                .build();
    }
}
