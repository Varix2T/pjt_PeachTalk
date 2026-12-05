package com.peachfive.peachtalk.voice.service;

import com.peachfive.peachtalk.common.exception.BusinessException;
import com.peachfive.peachtalk.common.exception.ErrorCode;
import com.peachfive.peachtalk.subscription.entity.UsageType;
import com.peachfive.peachtalk.subscription.service.UsageService;
import com.peachfive.peachtalk.voice.dto.AiTtsRequest;
import com.peachfive.peachtalk.voice.dto.AiTtsResponse;
import com.peachfive.peachtalk.voice.repository.MessageVoiceRepository;
import jakarta.annotation.PreDestroy;
import java.time.OffsetDateTime;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.task.TaskRejectedException;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 백그라운드 음성 합성 (S15P31C109-315).
 * VoiceService가 GENERATING을 차지하고 차감까지 끝낸 뒤 start로 넘긴다. 앱 요청은 기다리지 않고 202로 끝난다.
 *
 *   FastAPI POST /tts 성공 → READY + 저장 키
 *   실패·시간 초과·저장 오류 → FAILED + 차감 환불 (원인은 로그. 사용자가 다시 요청하면 재시도)
 *
 * 결과는 이 합성을 시작한 요청 시각(requestedAt)의 GENERATING일 때만 반영한다.
 * 멈춘 것으로 보고 다시 요청된 뒤 옛 합성이 늦게 끝나면 무시한다 (새 요청의 결과·차감을 건드리지 않는다).
 *
 * 스레드 풀을 빈으로 등록하지 않고 여기서 만든다.
 * Executor 빈을 등록하면 스프링 부트의 기본 작업 스레드 풀(applicationTaskExecutor)이 만들어지지 않을 수 있어서다.
 * 서버가 꺼지면 진행 중인 합성은 버린다 → GENERATING이 기준 시간을 넘으면 failed로 보여 다시 요청할 수 있다.
 */
@Service
public class VoiceSynthesisService {

    private static final Logger log = LoggerFactory.getLogger(VoiceSynthesisService.class);

    private final AiTtsClient aiTtsClient;
    private final MessageVoiceRepository messageVoiceRepository;
    private final UsageService usageService;
    private final TransactionTemplate transaction;   // 실패 처리(FAILED + 환불)를 한 번에 커밋한다
    private final ThreadPoolTaskExecutor executor;

    public VoiceSynthesisService(AiTtsClient aiTtsClient,
                                 MessageVoiceRepository messageVoiceRepository,
                                 UsageService usageService,
                                 PlatformTransactionManager transactionManager,
                                 @Value("${peachtalk.voice.synthesis.pool-size}") int poolSize,
                                 @Value("${peachtalk.voice.synthesis.queue-capacity}") int queueCapacity) {
        this.aiTtsClient = aiTtsClient;
        this.messageVoiceRepository = messageVoiceRepository;
        this.usageService = usageService;
        this.transaction = new TransactionTemplate(transactionManager);
        this.executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(poolSize);
        executor.setMaxPoolSize(poolSize);
        executor.setQueueCapacity(queueCapacity);
        executor.setThreadNamePrefix("voice-synthesis-");
        executor.initialize();
    }

    @PreDestroy
    void shutdown() {
        executor.shutdown();
    }

    /**
     * 합성을 백그라운드로 시작한다.
     * 스레드·대기 줄이 다 차서 받을 수 없으면 바로 FAILED + 환불하고 503 SERVICE_UNAVAILABLE
     */
    public void start(SynthesisJob job) {
        try {
            executor.execute(() -> synthesize(job));
        } catch (TaskRejectedException e) {
            log.warn("음성 합성 대기 줄이 가득 참: messageId={}", job.request().messageId());
            fail(job);
            throw new BusinessException(ErrorCode.SERVICE_UNAVAILABLE);
        }
    }

    // 합성 한 건. 예외를 밖으로 던지지 않는다 (백그라운드 스레드라 받을 곳이 없다)
    void synthesize(SynthesisJob job) {
        Long messageId = job.request().messageId();
        try {
            AiTtsResponse response = aiTtsClient.synthesize(job.request());
            int updated = messageVoiceRepository.markReady(messageId, job.requestedAt(), response.storageKey());
            if (updated == 0) {
                log.info("늦게 끝난 음성 합성 결과는 반영하지 않음: messageId={}", messageId);
            }
        } catch (AiTtsException e) {
            log.warn("음성 합성 실패: messageId={}, voiceId={}, reason={}, {}",
                    messageId, job.request().voiceId(), e.getReason(), e.getMessage());
            fail(job);
        } catch (RuntimeException e) {
            log.error("음성 합성 처리 중 오류: messageId={}", messageId, e);
            fail(job);
        }
    }

    /**
     * 이 합성의 GENERATING을 FAILED로 바꾼 경우에만 환불한다 (이미 다른 요청이 이어받았으면 그 요청의 차감이다).
     * FAILED와 환불을 한 트랜잭션으로 커밋한다 (S15P31C109-334). 따로 커밋하면 앱이 failed를 받고 바로 다시 요청할 때
     * 환불 전이라 한도 초과(429)가 날 수 있다. 둘 다 @Transactional(REQUIRED)이라 이 트랜잭션에 같이 들어간다.
     * 환불이 실패하면 FAILED도 되돌아가 GENERATING으로 남는다 → 기준 시간(3분) 뒤 failed로 보이고,
     * 그때 다시 요청하면 남아 있는 차감을 이어받아 재합성한다 (차감 키가 같아 두 번 세지 않는다)
     */
    void fail(SynthesisJob job) {
        Long messageId = job.request().messageId();
        try {
            transaction.executeWithoutResult(status -> {
                if (messageVoiceRepository.markFailed(messageId, job.requestedAt()) == 1) {
                    usageService.refund(job.memberId(), UsageType.TTS, usageKey(messageId));
                }
            });
        } catch (RuntimeException e) {
            // FAILED·환불 모두 반영되지 않았다. GENERATING이 기준 시간 뒤 failed로 보이고 다시 요청하면 이어받는다
            log.error("음성 합성 실패 처리 중 오류(FAILED·환불 모두 반영 안 됨): messageId={}, memberId={}",
                    messageId, job.memberId(), e);
        }
    }

    // 음성 사용량 차감 키. 같은 답변은 몇 번 요청해도 한 번만 센다
    static String usageKey(Long messageId) {
        return "tts:" + messageId;
    }

    /**
     * 합성 한 건의 입력.
     * requestedAt: 이 합성을 시작한 요청 시각 (message_voices.requested_at과 같은 값, 마이크로초까지)
     */
    public record SynthesisJob(Long memberId, AiTtsRequest request, OffsetDateTime requestedAt) {
    }
}
