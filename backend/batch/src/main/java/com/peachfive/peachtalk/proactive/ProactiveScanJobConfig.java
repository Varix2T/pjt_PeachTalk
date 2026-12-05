package com.peachfive.peachtalk.proactive;

import java.time.OffsetDateTime;
import java.util.Random;

import javax.sql.DataSource;

import com.peachfive.peachtalk.proactive.entity.ProactivePlan;
import com.peachfive.peachtalk.proactive.entity.ProactiveTriggerType;
import com.peachfive.peachtalk.proactive.repository.ProactivePlanRepository;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.batch.core.job.Job;
import org.springframework.batch.core.job.builder.JobBuilder;
import org.springframework.batch.core.repository.JobRepository;
import org.springframework.batch.core.step.Step;
import org.springframework.batch.core.step.builder.StepBuilder;
import org.springframework.batch.infrastructure.item.ItemProcessor;
import org.springframework.batch.infrastructure.item.ItemWriter;
import org.springframework.batch.infrastructure.item.database.JdbcCursorItemReader;
import org.springframework.batch.infrastructure.item.database.builder.JdbcCursorItemReaderBuilder;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.transaction.PlatformTransactionManager;

@Configuration
@EnableConfigurationProperties(ProactiveProperties.class)   // peachtalk.proactive.* 를 ProactiveProperties 빈으로
public class ProactiveScanJobConfig {
    private static final Logger log = LoggerFactory.getLogger(ProactiveScanJobConfig.class);

    // 보낼 시각 규칙. 순수 클래스를 빈으로 등록해 Processor가 주입받는다
    @Bean
    SendTimeRule sendTimeRule(ProactiveProperties properties) {
        return new SendTimeRule(properties.quietStart(), properties.quietEnd(), properties.zone(), new Random());
    }

    // 선제발화 대상 대화방. 거르기는 전부 여기(DB)서 하고, 보낼 시각 계산은 SendTimeRule(Java)이 한다 (설계 3절)
    //  - 기준 시각(마지막 메시지·마지막 계획 send_at 중 늦은 쪽) + 캐릭터 N시간 <= 지금
    //  - 회원이 ACTIVE이고 선제발화 수신 켬
    //  - 관리자가 숨긴 캐릭터(hidden_at 있음)의 대화방은 제외 (S15P31C109-404)
    //  - 같은 대화에 PLANNED 없음(일정 기반 계획 포함. 일정 스텝이 먼저 돈다), 연속 무응답 3회 미만
    //  - 회원당 하루 1건: 같은 회원에게 오늘(서비스 날짜) 나갈 예정(PLANNED)이거나 이미 나간(SENT) 계획 없음. 일정 계획도 센다.
    //    만든 시각(created_at) 24시간이 아니라 보낼 시각(send_at)의 날짜로 센다 (DailyPlanLimit 설명 참고).
    //    파라미터 ? 두 개는 서비스 시간대(peachtalk.proactive.zone). 계산한 보낼 시각이 내일이면 Processor가 그 날짜로 한 번 더 본다
    //  - 같은 회원의 대화방이 여럿이면 가장 최근 대화 하나만 (DISTINCT ON)
    static final String SCAN_SQL = """
            SELECT DISTINCT ON (c.member_id)
                   c.id AS conversation_id, c.member_id, c.character_id,
                   lm.last_message_at, lp.last_plan_at,
                   ch.proactive_min_hours, ch.proactive_max_hours,
                   COALESCE(lp.no_reply_streak, 0) AS no_reply_streak
            FROM conversations c
            JOIN characters ch ON ch.id = c.character_id AND ch.hidden_at IS NULL
            JOIN members mb ON mb.id = c.member_id AND mb.status = 'ACTIVE' AND mb.proactive_enabled
            JOIN LATERAL (
                SELECT MAX(m.created_at) AS last_message_at,
                       MAX(m.created_at) FILTER (WHERE m.role = 'USER') AS last_user_message_at
                FROM messages m
                WHERE m.conversation_id = c.id
            ) lm ON lm.last_message_at IS NOT NULL
            LEFT JOIN LATERAL (
                SELECT MAX(p.send_at) AS last_plan_at,
                       BOOL_OR(p.status = 'PLANNED') AS has_planned,
                       COUNT(*) FILTER (WHERE p.status = 'SENT' AND NOT p.replied
                                          AND p.send_at > COALESCE(lm.last_user_message_at, '-infinity')) AS no_reply_streak
                FROM proactive_plans p
                WHERE p.conversation_id = c.id
            ) lp ON TRUE
            WHERE GREATEST(lm.last_message_at, lp.last_plan_at) + ch.proactive_min_hours * interval '1 hour' <= now()
              AND NOT COALESCE(lp.has_planned, FALSE)
              AND COALESCE(lp.no_reply_streak, 0) < 3
              AND NOT EXISTS (
                  SELECT 1
                  FROM proactive_plans p2
                  JOIN conversations c2 ON c2.id = p2.conversation_id
                  WHERE c2.member_id = c.member_id
                    AND p2.status IN ('PLANNED', 'SENT')
                    AND (p2.send_at AT TIME ZONE ?)::date = (now() AT TIME ZONE ?)::date
              )
            ORDER BY c.member_id, lm.last_message_at DESC
            """;

    // Reader의 출력 타입 = ScanTarget (제네릭)
    // 매개변수는 DB 접속하기 위한 커넥션을 위해 Datasource 객체만
    @Bean
    JdbcCursorItemReader<ScanTarget> scanTargetReader(DataSource dataSource, ProactiveProperties properties) {
        String zone = properties.zone().getId();
        return new JdbcCursorItemReaderBuilder<ScanTarget>()
                .name("scanTargetReader")
                .dataSource(dataSource)
                .sql(SCAN_SQL)
                .queryArguments(zone, zone)   // SQL의 ? 두 개 (하루 1건의 "오늘"을 정하는 시간대)
                .rowMapper((rs, rowNum) -> new ScanTarget(
                        rs.getLong("conversation_id"),
                        rs.getLong("member_id"),
                        rs.getLong("character_id"),
                        rs.getObject("last_message_at", OffsetDateTime.class),
                        rs.getObject("last_plan_at", OffsetDateTime.class),   // 계획이 없으면 null
                        rs.getInt("proactive_min_hours"),
                        rs.getInt("proactive_max_hours"),
                        rs.getInt("no_reply_streak")))
                .build();
    }

    // Processor: 읽은 한 건(ScanTarget)을 저장할 한 건(ProactivePlan)으로 바꾼다.
    // null을 돌려주면 그 건은 Writer로 가지 않는다 (3회 무응답 등). SQL이 이미 걸러서 거의 안 생긴다.
    // 하루 1건은 SQL이 "오늘"만 봤으므로, 계산한 보낼 시각의 날짜로 한 번 더 확인한다.
    // (보낼 시각이 내일로 넘어갔는데 그 회원에게 내일 나갈 계획이 이미 있는 경우를 막는다)
    @Bean
    ItemProcessor<ScanTarget, ProactivePlan> scanTargetProcessor(SendTimeRule sendTimeRule,
                                                                 DailyPlanLimit dailyPlanLimit) {
        return target -> sendTimeRule.decide(
                        target.lastMessageAt(), target.lastPlanAt(),
                        target.minHours(), target.maxHours(), target.noReplyStreak(),
                        OffsetDateTime.now())
                .filter(sendAt -> !dailyPlanLimit.isUsed(target.memberId(), sendAt))
                .map(sendAt -> new ProactivePlan(target.conversationId(), sendAt, ProactiveTriggerType.IDLE))
                .orElse(null);
    }

    // Writer: 청크(최대 100건)의 계획을 한 번에 저장. 커밋은 Step이 청크마다 한다
    @Bean
    ItemWriter<ProactivePlan> planWriter(ProactivePlanRepository repository) {
        return chunk -> {
            repository.saveAll(chunk.getItems());
            log.info("선제발화 계획 {}건 저장", chunk.size());
        };
    }

    // chunk 지향 스텝은 reader랑 writer는 필수고 processor는 선택
    // 읽기(ScanTarget) → 변환(ProactivePlan) → 100건마다 저장·커밋
    @Bean
    Step scanStep(JobRepository jobRepository, PlatformTransactionManager transactionManager,
                  JdbcCursorItemReader<ScanTarget> scanTargetReader,
                  ItemProcessor<ScanTarget, ProactivePlan> scanTargetProcessor,
                  ItemWriter<ProactivePlan> planWriter) {
        return new StepBuilder("scanStep", jobRepository)
                .<ScanTarget, ProactivePlan>chunk(100)
                .reader(scanTargetReader)
                .processor(scanTargetProcessor)
                .writer(planWriter)
                .transactionManager(transactionManager)
                .build();
    }

    // 스캔 잡 = 일정 스캔(scheduleScanStep, 321) → IDLE 스캔(scanStep).
    // on("*").to(...): 일정 스텝이 어떻게 끝나든(실패 포함) IDLE 스캔은 돌린다. 일정 쪽 문제로 기존 선제발화까지 멈추지 않게
    @Bean
    Job proactiveScanJob(JobRepository jobRepository, Step scheduleScanStep, Step scanStep) {
        return new JobBuilder("proactiveScanJob", jobRepository)
                .start(scheduleScanStep).on("*").to(scanStep)
                .end()
                .build();
    }

}