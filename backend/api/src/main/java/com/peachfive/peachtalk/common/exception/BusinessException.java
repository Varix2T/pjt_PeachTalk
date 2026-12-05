package com.peachfive.peachtalk.common.exception;

// 기능 코드(Service·Controller)가 오류 상황에서 던지는 예외
// error response format 형식대로 예외 핸들러에게 던지기 위한 그릇으로,
// ErrorCode 하나를 담아 GlobalExceptionHandler까지 나르는 역할만 한다
public class BusinessException extends RuntimeException {

    private final ErrorCode errorCode;

    public BusinessException(ErrorCode errorCode) {
        super(errorCode.getMessage());
        this.errorCode = errorCode;
    }

    // 기본 메시지 대신 다른 메시지를 보낼 때
    public BusinessException(ErrorCode errorCode, String message) {
        super(message);
        this.errorCode = errorCode;
    }

    public ErrorCode getErrorCode() {
        return errorCode;
    }
}
