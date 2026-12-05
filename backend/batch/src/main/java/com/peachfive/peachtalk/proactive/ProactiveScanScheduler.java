package com.peachfive.peachtalk.proactive;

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
 * 스캔 잡을 때맞춰 실행한다 (기본 매시간 정각, peachtalk.proactive.scan-cron).
 * 실행 시각을 JobParameter(runAt)로 넣어 매번 새 JobInstance가 되게 한다.
 * 같은 파라미터로 두 번 돌리면 Spring Batch가 "이미 완료됨"으로 거절하기 때문이다.
 */
@Component
public class ProactiveScanScheduler {

    private static final Logger log = LoggerFactory.getLogger(ProactiveScanScheduler.class);

    private final JobOperator jobOperator;
    private final Job proactiveScanJob;

    public ProactiveScanScheduler(JobOperator jobOperator, @Qualifier("proactiveScanJob") Job proactiveScanJob) {
        this.jobOperator = jobOperator;
        this.proactiveScanJob = proactiveScanJob;
    }

    @Scheduled(cron = "${peachtalk.proactive.scan-cron}", zone = "${peachtalk.proactive.zone}")
    public void runScanJob() {
        String runAt = OffsetDateTime.now().format(DateTimeFormatter.ISO_OFFSET_DATE_TIME);
        JobParameters parameters = new JobParametersBuilder()
                .addString("runAt", runAt)
                .toJobParameters();
        try {
            JobExecution execution = jobOperator.start(proactiveScanJob, parameters);
            log.info("스캔 잡 실행 끝: runAt={}, status={}", runAt, execution.getStatus());
        } catch (Exception e) {
            // 이전 실행이 아직 도는 중이거나 DB 문제. 스케줄러 스레드가 죽지 않게 삼키고 다음 주기에 다시 시도한다
            log.error("스캔 잡 실행 실패: runAt={}", runAt, e);
        }
    }
}
