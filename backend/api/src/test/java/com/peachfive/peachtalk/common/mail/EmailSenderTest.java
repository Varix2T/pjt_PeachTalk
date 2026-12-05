package com.peachfive.peachtalk.common.mail;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.mail.MailSendException;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;

// 메일 발송 연결부 (S15P31C109-112). 실제 메일 서버에는 붙지 않는다 (JavaMailSender는 가짜 객체)
// 실제 Gmail 발송은 로컬에서 MAIL_CLIENT=smtp로 직접 확인한다
class EmailSenderTest {

    private static final String FROM = "peachtalk.team@gmail.com";

    // 설정값에 따라 어떤 구현이 등록되는지 확인하는 작은 컨텍스트 (DB·Redis 없이 뜬다)
    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
            .withBean(JavaMailSender.class, () -> mock(JavaMailSender.class))
            .withUserConfiguration(FakeEmailSender.class, SmtpEmailSender.class);

    // ===== 설정에 따른 구현 선택 =====

    @Test
    void withoutSetting_usesFake() {
        contextRunner.run(context -> {
            assertThat(context).hasSingleBean(EmailSender.class);
            assertThat(context.getBean(EmailSender.class)).isInstanceOf(FakeEmailSender.class);
        });
    }

    @Test
    void smtpSetting_usesSmtp() {
        contextRunner
                .withPropertyValues("peachtalk.mail.client=smtp", "peachtalk.mail.from=" + FROM,
                        "spring.mail.username=" + FROM, "spring.mail.password=app-password")
                .run(context -> {
                    assertThat(context).hasSingleBean(EmailSender.class);
                    assertThat(context.getBean(EmailSender.class)).isInstanceOf(SmtpEmailSender.class);
                });
    }

    @Test
    void smtpSetting_withoutPassword_failsToStart() {
        contextRunner
                .withPropertyValues("peachtalk.mail.client=smtp", "peachtalk.mail.from=" + FROM,
                        "spring.mail.username=" + FROM)
                .run(context -> assertThat(context).hasFailed()
                        .getFailure().rootCause().hasMessageContaining("MAIL_PASSWORD"));
    }

    @Test
    void smtpSetting_withoutFrom_failsToStart() {
        contextRunner
                .withPropertyValues("peachtalk.mail.client=smtp",
                        "spring.mail.username=" + FROM, "spring.mail.password=app-password")
                .run(context -> assertThat(context).hasFailed()
                        .getFailure().rootCause().hasMessageContaining("MAIL_FROM"));
    }

    // ===== SMTP 구현 =====

    @Test
    void smtp_sendsMessage_withFromToSubjectText() {
        JavaMailSender mailSender = mock(JavaMailSender.class);
        EmailSender sender = new SmtpEmailSender(mailSender, FROM, FROM, "app-password");

        sender.send("fan01@example.com", "[피치톡] 인증 코드", "인증 코드: 482915");

        ArgumentCaptor<SimpleMailMessage> captor = ArgumentCaptor.forClass(SimpleMailMessage.class);
        verify(mailSender).send(captor.capture());
        SimpleMailMessage message = captor.getValue();
        assertThat(message.getFrom()).isEqualTo(FROM);
        assertThat(message.getTo()).containsExactly("fan01@example.com");
        assertThat(message.getSubject()).isEqualTo("[피치톡] 인증 코드");
        assertThat(message.getText()).isEqualTo("인증 코드: 482915");
    }

    @Test
    void smtp_mailServerFailure_throwsEmailSendException() {
        JavaMailSender mailSender = mock(JavaMailSender.class);
        doThrow(new MailSendException("connection refused")).when(mailSender).send(any(SimpleMailMessage.class));
        EmailSender sender = new SmtpEmailSender(mailSender, FROM, FROM, "app-password");

        assertThatThrownBy(() -> sender.send("fan01@example.com", "제목", "본문"))
                .isInstanceOf(EmailSendException.class)
                .hasCauseInstanceOf(MailSendException.class);
    }

    // ===== 가짜 구현 =====

    @Test
    void fake_recordsMessage_withoutSending() {
        FakeEmailSender sender = new FakeEmailSender();

        sender.send("fan01@example.com", "제목1", "본문1");
        sender.send("fan01@example.com", "제목2", "본문2");
        sender.send("other@example.com", "제목3", "본문3");

        assertThat(sender.countSentTo("fan01@example.com")).isEqualTo(2);
        assertThat(sender.lastSentTo("fan01@example.com")).get()
                .extracting(FakeEmailSender.SentEmail::text).isEqualTo("본문2");
        assertThat(sender.lastSentTo("nobody@example.com")).isEmpty();
    }

    @Test
    void fake_keepsOnlyRecentRecords() {
        FakeEmailSender sender = new FakeEmailSender();

        for (int i = 0; i < FakeEmailSender.MAX_RECORDS + 5; i++) {
            sender.send("fan01@example.com", "제목", "본문" + i);
        }

        assertThat(sender.countSentTo("fan01@example.com")).isEqualTo(FakeEmailSender.MAX_RECORDS);
        assertThat(sender.lastSentTo("fan01@example.com")).get()
                .extracting(FakeEmailSender.SentEmail::text).isEqualTo("본문" + (FakeEmailSender.MAX_RECORDS + 4));
    }

    @Test
    void fake_masksEmailInLog() {
        assertThat(FakeEmailSender.maskEmail("fan01@example.com")).isEqualTo("fa***@example.com");
        assertThat(FakeEmailSender.maskEmail("a@example.com")).isEqualTo("a***@example.com");
        assertThat(FakeEmailSender.maskEmail("no-at-sign")).isEqualTo("***");
    }
}
