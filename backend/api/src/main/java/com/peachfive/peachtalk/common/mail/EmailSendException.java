package com.peachfive.peachtalk.common.mail;

// 메일을 보내지 못함 (메일 서버 연결 실패·인증 실패·시간 초과 등)
// 원인 예외의 메시지에는 메일 주소가 들어갈 수 있어 메시지를 따로 붙이지 않는다. 원인은 cause로만 남긴다
public class EmailSendException extends RuntimeException {

    public EmailSendException(Throwable cause) {
        super("메일을 보내지 못했습니다.", cause);
    }
}
