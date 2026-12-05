package com.peachfive.peachtalk.proactive.schedule;

import com.peachfive.peachtalk.proactive.ProactiveProperties;
import java.time.OffsetDateTime;
import org.springframework.batch.core.repository.JobRepository;
import org.springframework.batch.core.step.Step;
import org.springframework.batch.core.step.builder.StepBuilder;
import org.springframework.batch.core.step.tasklet.Tasklet;
import org.springframework.batch.infrastructure.repeat.RepeatStatus;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.transaction.PlatformTransactionManager;

/**
 * 일정 스캔 스텝 (S15P31C109-321). 스캔 잡(proactiveScanJob)의 첫 스텝으로, IDLE 스캔(scanStep)보다 먼저 돈다.
 * 먼저 도는 이유: 일정 계획이 PLANNED로 들어가 있으면 IDLE 스캔 SQL이 그 대화방을 건너뛴다.
 *
 * 청크가 아니라 Tasklet인 이유: 대화방마다 FastAPI(일정 API)를 부르는 일이라, 한 번 실패하면 남은 대화방을 멈추는
 * 반복문 하나로 쓰는 편이 단순하다 (발송 잡이 Tasklet인 것과 같은 이유: 외부 호출이 낀 처리).
 * 한계: 스캔 1번이 트랜잭션 1개라 일정 조회를 기다리는 동안 DB 커넥션 하나를 잡는다. 대상은 SQL로 먼저 줄인다.
 */
@Configuration
public class ScheduleScanStepConfig {

    // 보낼 시각 규칙. 순수 클래스를 빈으로 등록한다 (야간 규칙은 IDLE과 같은 설정)
    @Bean
    ScheduleSendTimeRule scheduleSendTimeRule(ProactiveProperties properties) {
        return new ScheduleSendTimeRule(properties.scheduleMorningTime(), properties.scheduleEveningTime(),
                properties.quietHours());
    }

    @Bean
    Tasklet scheduleScanTasklet(SchedulePlanService planService) {
        return (contribution, chunkContext) -> {
            int created = planService.planAll(OffsetDateTime.now());
            contribution.incrementWriteCount(created);   // 메타 테이블 기록: write = 만든 계획 수
            return RepeatStatus.FINISHED;
        };
    }

    @Bean
    Step scheduleScanStep(JobRepository jobRepository, PlatformTransactionManager transactionManager,
                          Tasklet scheduleScanTasklet) {
        return new StepBuilder("scheduleScanStep", jobRepository)
                .tasklet(scheduleScanTasklet, transactionManager)
                .build();
    }
}
