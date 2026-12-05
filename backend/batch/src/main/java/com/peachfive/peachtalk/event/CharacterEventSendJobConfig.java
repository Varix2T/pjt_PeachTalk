package com.peachfive.peachtalk.event;

import com.peachfive.peachtalk.event.CharacterEventSendService.Outcome;
import com.peachfive.peachtalk.event.entity.CharacterEvent;
import com.peachfive.peachtalk.event.entity.CharacterEventDelivery;
import com.peachfive.peachtalk.event.entity.CharacterEventDeliveryStatus;
import com.peachfive.peachtalk.event.entity.CharacterEventStatus;
import com.peachfive.peachtalk.event.repository.CharacterEventDeliveryRepository;
import com.peachfive.peachtalk.event.repository.CharacterEventRepository;
import java.time.OffsetDateTime;
import java.util.Optional;
import org.springframework.batch.core.job.Job;
import org.springframework.batch.core.job.builder.JobBuilder;
import org.springframework.batch.core.repository.JobRepository;
import org.springframework.batch.core.step.Step;
import org.springframework.batch.core.step.builder.StepBuilder;
import org.springframework.batch.core.step.tasklet.Tasklet;
import org.springframework.batch.infrastructure.item.ExecutionContext;
import org.springframework.batch.infrastructure.repeat.RepeatStatus;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.transaction.PlatformTransactionManager;

/**
 * 캐릭터 이벤트 메시지 발송 잡 (S15P31C109-418, 설계: backend/docs/character-event-message.md 2절).
 * 구조: characterEventSendJob → eventSendStep(Tasklet). 선제발화 발송 잡과 같은 이유로 Tasklet이다
 * (발송 1건마다 "잠금 → 저장 → 커밋 뒤 해제"가 한 덩어리). execute() 1번 = 일 1건 = 트랜잭션 1개이고, 순서는
 *  1. 시각이 된 SCHEDULED 이벤트가 있으면 하나 펼친다
 *  2. 없으면 이번 실행에서 아직 보지 않은 PENDING 발송 1건을 보낸다 (잠금 실패로 남은 건은 다음 분 실행에서 다시 본다)
 *  3. 둘 다 없으면 남은 PENDING이 없는 SENDING 이벤트를 DONE으로 바꾸고 끝낸다
 * 메타 기록: write = 보낸 수, filter = 보류·실패 수
 */
@Configuration
@EnableConfigurationProperties(CharacterEventProperties.class)   // peachtalk.event.* 를 CharacterEventProperties 빈으로
public class CharacterEventSendJobConfig {

    // 이번 실행에서 마지막으로 본 발송 ID. 잠금 실패로 PENDING에 남은 건을 같은 실행에서 다시 집지 않게 한다
    static final String CURSOR_KEY = "lastDeliveryId";

    @Bean
    Tasklet characterEventSendTasklet(CharacterEventRepository eventRepository,
                                      CharacterEventDeliveryRepository deliveryRepository,
                                      CharacterEventSendService sendService) {
        return (contribution, chunkContext) -> {
            Optional<CharacterEvent> due = eventRepository.findFirstByStatusAndSendAtLessThanEqualOrderBySendAtAscIdAsc(
                    CharacterEventStatus.SCHEDULED, OffsetDateTime.now());
            if (due.isPresent()) {
                sendService.expand(due.get().getId());
                return RepeatStatus.CONTINUABLE;
            }

            ExecutionContext context = chunkContext.getStepContext().getStepExecution().getExecutionContext();
            long cursor = context.getLong(CURSOR_KEY, 0L);
            Optional<CharacterEventDelivery> next = deliveryRepository.findFirstByStatusAndIdGreaterThanOrderByIdAsc(
                    CharacterEventDeliveryStatus.PENDING, cursor);
            if (next.isPresent()) {
                context.putLong(CURSOR_KEY, next.get().getId());
                if (sendService.deliver(next.get()) == Outcome.SENT) {
                    contribution.incrementWriteCount(1);
                } else {
                    contribution.incrementFilterCount(1);
                }
                return RepeatStatus.CONTINUABLE;
            }

            eventRepository.finishSendingWithoutPending();
            return RepeatStatus.FINISHED;
        };
    }

    @Bean
    Step eventSendStep(JobRepository jobRepository, PlatformTransactionManager transactionManager,
                       Tasklet characterEventSendTasklet) {
        return new StepBuilder("eventSendStep", jobRepository)
                .tasklet(characterEventSendTasklet, transactionManager)
                .build();
    }

    @Bean
    Job characterEventSendJob(JobRepository jobRepository, Step eventSendStep) {
        return new JobBuilder("characterEventSendJob", jobRepository)
                .start(eventSendStep)
                .build();
    }
}
