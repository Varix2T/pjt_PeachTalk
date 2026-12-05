package com.peachfive.peachtalk.proactive;

import com.peachfive.peachtalk.proactive.entity.ProactivePlanStatus;
import com.peachfive.peachtalk.proactive.repository.ProactivePlanRepository;
import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.batch.core.job.Job;
import org.springframework.batch.core.job.JobExecution;
import org.springframework.batch.core.job.parameters.JobParameters;
import org.springframework.batch.core.job.parameters.JobParametersBuilder;
import org.springframework.batch.core.launch.JobOperator;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 발송 폴링 (설계 1절): 매분 "시각이 지난 PLANNED 계획이 있나"를 1행만 조회하고, 있을 때만 발송 잡을 띄운다.
 * 잡을 매분 띄우면 메타 테이블에 하루 1,440행의 빈 실행 기록이 쌓이므로 조회를 잡 밖에 둔다.
 * 스케줄러 스레드가 1개라 발송 잡이 도는 동안 스캔 잡은 기다렸다 돈다 (동시 실행 없음).
 */
@Component
public class ProactiveSendScheduler {

    private static final Logger log = LoggerFactory.getLogger(ProactiveSendScheduler.class);

    private final ProactivePlanRepository planRepository;
    private final JobOperator jobOperator;
    private final Job proactiveSendJob;

    public ProactiveSendScheduler(ProactivePlanRepository planRepository, JobOperator jobOperator,
                                  @Qualifier("proactiveSendJob") Job proactiveSendJob) {
        this.planRepository = planRepository;
        this.jobOperator = jobOperator;
        this.proactiveSendJob = proactiveSendJob;
    }

    @Scheduled(cron = "${peachtalk.proactive.send-cron}", zone = "${peachtalk.proactive.zone}")
    public void runSendJobIfDue() {
        OffsetDateTime now = OffsetDateTime.now();
        if (!planRepository.existsByStatusAndSendAtLessThanEqual(ProactivePlanStatus.PLANNED, now)) {
            return;
        }
        String runAt = now.format(DateTimeFormatter.ISO_OFFSET_DATE_TIME);
        JobParameters parameters = new JobParametersBuilder().addString("runAt", runAt).toJobParameters();
        try {
            JobExecution execution = jobOperator.start(proactiveSendJob, parameters);
            log.info("발송 잡 실행 끝: runAt={}, status={}", runAt, execution.getStatus());
        } catch (Exception e) {
            log.error("발송 잡 실행 실패: runAt={}", runAt, e);
        }
    }
}
