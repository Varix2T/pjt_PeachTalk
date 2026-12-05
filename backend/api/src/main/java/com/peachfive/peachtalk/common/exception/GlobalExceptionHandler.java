package com.peachfive.peachtalk.common.exception;

import com.peachfive.peachtalk.common.response.ErrorResponse;
import java.time.format.DateTimeParseException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.validation.FieldError;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.multipart.support.MissingServletRequestPartException;
import org.springframework.web.servlet.resource.NoResourceFoundException;


// toResponse -> 직접 만든 private 메서드

// @RestControllerAdvice: 모든 @RestController에서 빠져나온 예외를 이 클래스 한 곳에서 받겠다는 표시.
// 안에 있는 @ExceptionHandler(예외 타입) 메서드 중 타입이 맞는 것이 호출되고,
// 그 메서드가 돌려주는 값이 그대로 앱 응답(JSON)이 된다.
@RestControllerAdvice
public class GlobalExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

    private static final String INVALID_DATE_MESSAGE = "날짜 형식이 올바르지 않습니다. YYYY-MM-DD 형식으로 입력해 주세요.";

    // 우리 기능 코드가 던진 예외. 상태는 ErrorCode에서, 메시지는 예외에 담긴 것을 쓴다.
    // 메시지 없이 던졌으면 ErrorCode의 기본 메시지가 담겨 있다.
    @ExceptionHandler(BusinessException.class)
    public ResponseEntity<ErrorResponse> handleBusiness(BusinessException e) {
        return toResponse(e.getErrorCode(), e.getMessage());
    }

    // 요청 본문 JSON이 깨졌거나 타입이 안 맞을 때 (Spring이 던짐)
    // 날짜 값만 형식이 틀린 경우(예: 생일 2001-13-01)는 사용자가 고칠 수 있는 입력 오류라 사유를 알려 준다
    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<ErrorResponse> handleUnreadable(HttpMessageNotReadableException e) {
        if (hasCause(e, DateTimeParseException.class)) {
            return toResponse(ErrorCode.VALIDATION_FAILED, INVALID_DATE_MESSAGE);
        }
        return toResponse(ErrorCode.INVALID_REQUEST);
    }

    // @Valid를 붙인 요청 DTO의 검증이 실패했을 때 (Spring이 던짐)
    // DTO 어노테이션에 적은 message 중 첫 번째를 그대로 앱에 보낸다
    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<ErrorResponse> handleValidation(MethodArgumentNotValidException e) {
        String message = e.getBindingResult().getFieldErrors().stream()
                .findFirst()
                .map(FieldError::getDefaultMessage)
                .orElse(ErrorCode.VALIDATION_FAILED.getMessage());
        return toResponse(ErrorCode.VALIDATION_FAILED, message);
    }

    // multipart 요청에 필수 파트(예: 회원가입의 request)가 없을 때 (Spring이 던짐)
    @ExceptionHandler(MissingServletRequestPartException.class)
    public ResponseEntity<ErrorResponse> handleMissingPart(MissingServletRequestPartException e) {
        return toResponse(ErrorCode.INVALID_REQUEST);
    }

    // 필수 쿼리 파라미터가 없을 때 (예: 검색 API에 q 없음) (Spring이 던짐)
    @ExceptionHandler(MissingServletRequestParameterException.class)
    public ResponseEntity<ErrorResponse> handleMissingParameter(MissingServletRequestParameterException e) {
        return toResponse(ErrorCode.INVALID_REQUEST);
    }

    // 쿼리 파라미터·경로 변수의 타입이 안 맞을 때 (예: cursor=abc, /chats/abc) (Spring이 던짐)
    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    public ResponseEntity<ErrorResponse> handleTypeMismatch(MethodArgumentTypeMismatchException e) {
        return toResponse(ErrorCode.INVALID_REQUEST);
    }

    // 지원하지 않는 Content-Type으로 보냈을 때 (예: multipart 주소에 JSON 본문) (Spring이 던짐)
    @ExceptionHandler(HttpMediaTypeNotSupportedException.class)
    public ResponseEntity<ErrorResponse> handleUnsupportedMediaType(HttpMediaTypeNotSupportedException e) {
        return toResponse(ErrorCode.INVALID_REQUEST);
    }

    // 업로드 파일이 spring.servlet.multipart.max-file-size를 넘었을 때 (Spring이 던짐)
    @ExceptionHandler(MaxUploadSizeExceededException.class)
    public ResponseEntity<ErrorResponse> handleMaxUploadSize(MaxUploadSizeExceededException e) {
        return toResponse(ErrorCode.FILE_TOO_LARGE);
    }

    // 없는 주소를 호출했을 때 (Spring이 던짐)
    @ExceptionHandler(NoResourceFoundException.class)
    public ResponseEntity<ErrorResponse> handleNoResource(NoResourceFoundException e) {
        return toResponse(ErrorCode.NOT_FOUND);
    }

    // 저장소(Redis 등)에 잠시 닿지 않을 때. 서버 코드 문제가 아니라 일시적인 장애라 503으로 알리고, 앱은 잠시 후 다시 시도한다
    // - RedisConnectionFailureException: Redis에 연결하지 못함 (꺼져 있음·포트 막힘)
    // - QueryTimeoutException: 연결은 됐지만 응답이 제한 시간 안에 오지 않음 (Redis 명령·DB 쿼리 시간 초과)
    // 회원가입·로그인·토큰 재발급·로그아웃은 Refresh Token을 Redis에 저장·삭제하므로 Redis 장애 시 이 응답이 나간다
    @ExceptionHandler({RedisConnectionFailureException.class, QueryTimeoutException.class})
    public ResponseEntity<ErrorResponse> handleStorageUnavailable(RuntimeException e) {
        log.warn("저장소 연결 실패·시간 초과: {}", e.toString());
        return toResponse(ErrorCode.SERVICE_UNAVAILABLE);
    }

    // 위에서 못 잡은 나머지 전부. 원인은 로그에만 남기고 앱에는 내부 오류로만 알린다.
    @ExceptionHandler(Exception.class)
    public ResponseEntity<ErrorResponse> handleUnexpected(Exception e) {
        log.error("처리되지 않은 예외", e);
        return toResponse(ErrorCode.INTERNAL_ERROR);
    }

    // 예외의 원인을 끝까지 따라가며 해당 종류가 있는지 본다
    private static boolean hasCause(Throwable e, Class<? extends Throwable> type) {
        for (Throwable cause = e; cause != null; cause = cause.getCause()) {
            if (type.isInstance(cause)) {
                return true;
            }
            if (cause.getCause() == cause) {
                return false;
            }
        }
        return false;
    }

    private ResponseEntity<ErrorResponse> toResponse(ErrorCode errorCode) {
        return toResponse(errorCode, errorCode.getMessage());
    }

    private ResponseEntity<ErrorResponse> toResponse(ErrorCode errorCode, String message) {
        return ResponseEntity.status(errorCode.getStatus()).body(ErrorResponse.of(errorCode, message));
        // HTTP 상태코드는 errorCode의 status 필드에서 가져오고, body에는 ErrorResponse를 담는다
    }
}
