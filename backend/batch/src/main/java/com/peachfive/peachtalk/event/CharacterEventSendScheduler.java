package com.peachfive.peachtalk.event;

import com.peachfive.peachtalk.event.entity.CharacterEventStatus;
import com.peachfive.peachtalk.event.repository.CharacterEventRepository;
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
 * 캐릭터 이벤트 메시지 발송 폴링 (S15P31C109-418): 매분 "시각이 된 SCHEDULED가 있나 / 보내는 중(SENDING)인 이벤트가 있나"만 보고,
 * 있을 때만 발송 잡을 띄운다. 선제발화 발송 폴링과 같은 이유로 조회를 잡 밖에 둔다(빈 실행 기록을 쌓지 않는다).
 * SENDING이 남아 있으면(잠금 실패로 PENDING이 남음) 매분 다시 띄워 그 건들을 다시 시도한다.
 * 스케줄러 스레드가 1개라 선제발화 잡과 동시에 돌지 않는다 (BatchExecutionGuard도 DB 잠금으로 한 번 더 막는다).
 */
@Component
public class CharacterEventSendScheduler {

    private static final Logger log = LoggerFactory.getLogger(CharacterEventSendScheduler.class);

    private final CharacterEventRepository eventRepository;
    private final JobOperator jobOperator;
    private final Job characterEventSendJob;

    public CharacterEventSendScheduler(CharacterEventRepository eventRepository, JobOperator jobOperator,
                                       @Qualifier("characterEventSendJob") Job characterEventSendJob) {
        this.eventRepository = eventRepository;
        this.jobOperator = jobOperator;
        this.characterEventSendJob = characterEventSendJob;
    }

    @Scheduled(cron = "${peachtalk.event.send-cron}", zone = "${peachtalk.proactive.zone}")
    public void runSendJobIfDue() {
        OffsetDateTime now = OffsetDateTime.now();
        if (!eventRepository.existsByStatusAndSendAtLessThanEqual(CharacterEventStatus.SCHEDULED, now)
                && !eventRepository.existsByStatus(CharacterEventStatus.SENDING)) {
            return;
        }
        String runAt = now.format(DateTimeFormatter.ISO_OFFSET_DATE_TIME);
        JobParameters parameters = new JobParametersBuilder().addString("runAt", runAt).toJobParameters();
        try {
            JobExecution execution = jobOperator.start(characterEventSendJob, parameters);
            log.info("이벤트 발송 잡 실행 끝: runAt={}, status={}", runAt, execution.getStatus());
        } catch (Exception e) {
            log.error("이벤트 발송 잡 실행 실패: runAt={}", runAt, e);
        }
    }
}
