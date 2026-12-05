package com.peachfive.peachtalk.common.mail;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.mail.MailException;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

// SMTP 메일 발송 연결부. peachtalk.mail.client=smtp 일 때 등록된다 (S15P31C109-112)
// 접속 정보는 spring.mail.*(MAIL_HOST·MAIL_PORT·MAIL_USERNAME·MAIL_PASSWORD)이고 Spring이 JavaMailSender를 만들어 준다
// 지금은 Gmail(smtp.gmail.com:587, STARTTLS) + 앱 비밀번호를 쓴다
//
// 계정·비밀번호·보내는 주소가 비어 있으면 앱이 시작하지 않는다 (서버에 설정이 빠진 걸 첫 발송 때가 아니라 배포 때 알기 위해)
// 비밀번호와 메일 본문(인증 코드)은 로그에 남기지 않는다
@Component
@ConditionalOnProperty(name = "peachtalk.mail.client", havingValue = "smtp")
public class SmtpEmailSender implements EmailSender {

    private final JavaMailSender mailSender;
    private final String from;

    public SmtpEmailSender(JavaMailSender mailSender,
                           @Value("${peachtalk.mail.from:}") String from,
                           @Value("${spring.mail.username:}") String username,
                           @Value("${spring.mail.password:}") String password) {
        validate(from, username, password);
        this.mailSender = mailSender;
        this.from = from;
    }

    @Override
    public void send(String to, String subject, String text) {
        SimpleMailMessage message = new SimpleMailMessage();
        message.setFrom(from);
        message.setTo(to);
        message.setSubject(subject);
        message.setText(text);
        try {
            mailSender.send(message);
        } catch (MailException e) {
            throw new EmailSendException(e);
        }
    }

    private static void validate(String from, String username, String password) {
        if (!StringUtils.hasText(username) || !StringUtils.hasText(password)) {
            throw new IllegalStateException("MAIL_CLIENT=smtp 일 때는 MAIL_USERNAME·MAIL_PASSWORD 환경변수가 필요합니다.");
        }
        if (!StringUtils.hasText(from)) {
            throw new IllegalStateException("MAIL_CLIENT=smtp 일 때는 MAIL_FROM 환경변수가 필요합니다. (Gmail은 MAIL_USERNAME과 같은 주소)");
        }
    }
}
