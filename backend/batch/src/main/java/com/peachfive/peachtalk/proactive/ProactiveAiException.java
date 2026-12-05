package com.peachfive.peachtalk.proactive;

/** FastAPI 선제발화 호출 실패 (연결 실패·시간 초과·오류 응답). 발송 서비스가 잡아 계획을 CANCELED로 닫는다 */
public class ProactiveAiException extends RuntimeException {

    private final boolean timeout;

    public ProactiveAiException(String message, boolean timeout, Throwable cause) {
        super(message, cause);
        this.timeout = timeout;
    }

    public boolean isTimeout() {
        return timeout;
    }
}
