package com.peachfive.peachtalk.common.mail;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

// [가짜 구현] 메일을 실제로 보내지 않고 서버 로그에 남긴다 (로컬 개발·테스트용)
// 로컬에서는 로그에 찍힌 본문(인증 코드)을 보고 다음 단계를 진행한다
// 서버에서는 반드시 smtp로 둔다. fake면 사용자에게 메일이 가지 않고 본문이 서버 로그에 남는다
//
// peachtalk.mail.client=fake 이거나 값이 없으면 등록된다
@Component
@ConditionalOnProperty(name = "peachtalk.mail.client", havingValue = "fake", matchIfMissing = true)
public class FakeEmailSender implements EmailSender {

    private static final Logger log = LoggerFactory.getLogger(FakeEmailSender.class);

    // 테스트용 기록은 최근 것만 남긴다 (오래 띄워 둔 로컬 서버에서 계속 쌓이지 않게)
    static final int MAX_RECORDS = 100;

    public record SentEmail(String to, String subject, String text) {
    }

    private final List<SentEmail> sent = new ArrayList<>();

    @Override
    public void send(String to, String subject, String text) {
        log.info("[가짜 메일] 실제로 보내지 않음. 받는 사람={}, 제목={}\n{}", maskEmail(to), subject, text);
        synchronized (sent) {
            if (sent.size() >= MAX_RECORDS) {
                sent.remove(0);
            }
            sent.add(new SentEmail(to, subject, text));
        }
    }

    // 테스트용: 이 주소로 가장 최근에 보낸 메일
    public Optional<SentEmail> lastSentTo(String to) {
        synchronized (sent) {
            for (int i = sent.size() - 1; i >= 0; i--) {
                if (sent.get(i).to().equals(to)) {
                    return Optional.of(sent.get(i));
                }
            }
            return Optional.empty();
        }
    }

    // 테스트용: 이 주소로 보낸 메일 수
    public long countSentTo(String to) {
        synchronized (sent) {
            return sent.stream().filter(email -> email.to().equals(to)).count();
        }
    }

    // 로그에는 메일 주소 앞부분을 가린다 (fan01@example.com → fa***@example.com)
    static String maskEmail(String email) {
        if (email == null) {
            return null;
        }
        int at = email.indexOf('@');
        if (at <= 0) {
            return "***";
        }
        String local = email.substring(0, at);
        String visible = local.length() <= 2 ? local.substring(0, 1) : local.substring(0, 2);
        return visible + "***" + email.substring(at);
    }
}
