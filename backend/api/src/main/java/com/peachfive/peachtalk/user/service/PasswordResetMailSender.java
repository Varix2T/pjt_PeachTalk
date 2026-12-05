package com.peachfive.peachtalk.user.service;

import com.peachfive.peachtalk.common.mail.EmailSender;
import jakarta.annotation.PreDestroy;
import java.time.Duration;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.task.TaskRejectedException;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.stereotype.Component;

/**
 * 비밀번호 재설정 인증 코드 메일을 백그라운드로 보낸다 (S15P31C109-112).
 * SMTP 발송은 1~3초 걸리므로 요청을 붙잡지 않고, 응답(204)을 보낸 뒤 보낸다.
 *
 * 보내지 못해도(메일 서버 장애·대기 줄이 가득 참) 앱 응답은 바뀌지 않는다. 원인은 로그로 남긴다.
 * 사용자는 메일이 안 오면 60초 뒤 다시 요청한다. 응답이 달라지면 가입 여부가 드러나므로 오류로 알리지 않는다.
 *
 * 스레드 풀은 빈으로 등록하지 않고 여기서 만든다 (VoiceSynthesisService와 같은 이유: 기본 작업 스레드 풀을 막지 않게).
 * 서버가 꺼지면 아직 못 보낸 메일은 버린다.
 */
@Component
public class PasswordResetMailSender {

    private static final Logger log = LoggerFactory.getLogger(PasswordResetMailSender.class);

    static final String SUBJECT = "[피치톡] 비밀번호 재설정 인증 코드";

    private final EmailSender emailSender;
    private final Duration codeTtl;
    private final ThreadPoolTaskExecutor executor;

    public PasswordResetMailSender(EmailSender emailSender,
                                   @Value("${peachtalk.password-reset.code-ttl}") Duration codeTtl,
                                   @Value("${peachtalk.password-reset.mail.pool-size}") int poolSize,
                                   @Value("${peachtalk.password-reset.mail.queue-capacity}") int queueCapacity) {
        this.emailSender = emailSender;
        this.codeTtl = codeTtl;
        this.executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(poolSize);
        executor.setMaxPoolSize(poolSize);
        executor.setQueueCapacity(queueCapacity);
        executor.setThreadNamePrefix("password-reset-mail-");
        executor.initialize();
    }

    @PreDestroy
    void shutdown() {
        executor.shutdown();
    }

    // 메일을 대기 줄에 넣고 바로 돌아온다. 예외를 던지지 않는다
    public void sendCodeLater(Long memberId, String to, String code) {
        try {
            executor.execute(() -> send(memberId, to, code));
        } catch (TaskRejectedException e) {
            log.warn("비밀번호 재설정 메일 대기 줄이 가득 차 보내지 못함: memberId={}", memberId);
        }
    }

    // 백그라운드에서 한 통 보낸다. 받을 곳이 없으므로 예외를 밖으로 던지지 않는다
    // 메일 주소·코드는 로그에 남기지 않는다 (회원 ID로 찾는다)
    void send(Long memberId, String to, String code) {
        try {
            emailSender.send(to, SUBJECT, body(code));
        } catch (RuntimeException e) {
            log.warn("비밀번호 재설정 메일을 보내지 못함: memberId={}", memberId, e);
        }
    }

    String body(String code) {
        return """
                피치톡 비밀번호 재설정 인증 코드입니다.

                인증 코드: %s

                앱의 비밀번호 재설정 화면에 이 코드를 입력해 주세요.
                코드는 %d분 동안 한 번만 쓸 수 있어요.

                비밀번호 재설정을 요청하지 않았다면 이 메일을 무시해 주세요. 비밀번호는 바뀌지 않습니다.
                """.formatted(code, codeTtl.toMinutes());
    }
}
