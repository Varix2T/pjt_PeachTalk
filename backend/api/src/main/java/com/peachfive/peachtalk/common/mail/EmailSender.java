package com.peachfive.peachtalk.common.mail;

// 메일 발송 연결부 (S15P31C109-112). 기능 코드는 이 인터페이스만 쓰고, 실제 수단은 설정으로 고른다
// - peachtalk.mail.client=fake (기본): FakeEmailSender. 보내지 않고 로그만 남긴다 (개발·테스트용)
// - peachtalk.mail.client=smtp: SmtpEmailSender. SMTP(지금은 Gmail)로 실제 발송
// 다른 수단(SES 등)은 구현체를 하나 더 만들고 설정값을 추가하면 된다
public interface EmailSender {

    // 글자만 있는 메일 한 통을 보낸다. 받는 사람 한 명
    // 보내지 못하면 EmailSendException. 메일 서버를 기다리므로 요청 처리 중에 바로 부르지 말고 응답 뒤에 부른다
    void send(String to, String subject, String text);
}
