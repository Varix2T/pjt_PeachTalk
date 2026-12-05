package com.peachfive.peachtalk.common.response;

import com.peachfive.peachtalk.common.exception.ErrorCode;

public record ErrorResponse(String code, String message) {

    public static ErrorResponse of(ErrorCode errorCode) {
        return new ErrorResponse(errorCode.name(), errorCode.getMessage());
        // errorCode.name(): enum 상수 이름
    }

    // 같은 코드라도 상황마다 다른 메시지를 보낼 때 사용
    public static ErrorResponse of(ErrorCode errorCode, String message) {
        return new ErrorResponse(errorCode.name(), message);
    }
}
