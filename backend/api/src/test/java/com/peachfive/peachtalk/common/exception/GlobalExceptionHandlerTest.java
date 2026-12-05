package com.peachfive.peachtalk.common.exception;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.peachfive.peachtalk.common.security.MemberAccessChecker;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

// 테스트용 컨트롤러 하나만 띄운다. GlobalExceptionHandler(@RestControllerAdvice)는 자동으로 함께 뜬다
// 보안 필터는 이 테스트의 대상이 아니므로 끈다 (보안 동작은 SecurityConfigTest에서 확인)
// controllers 지정: 실제 컨트롤러(AuthController 등)는 띄우지 않는다
@WebMvcTest(controllers = GlobalExceptionHandlerTest.ThrowingController.class)
@AutoConfigureMockMvc(addFilters = false)
@Import(GlobalExceptionHandlerTest.ThrowingController.class)
class GlobalExceptionHandlerTest {

    @Autowired
    private MockMvc mockMvc;

    // WebMvcConfig(관리자 인터셉터)가 필요로 한다. 회원 기능은 이 테스트에서 띄우지 않으므로 가짜로 둔다
    @MockitoBean
    private MemberAccessChecker memberAccessChecker;

    // 일부러 예외를 내는 테스트 전용 컨트롤러. 실제 서비스 코드에는 없다
    @RestController
    static class ThrowingController {

        @GetMapping("/test/business")
        String business() {
            throw new BusinessException(ErrorCode.NOT_FOUND);
        }

        @PostMapping("/test/body")
        String body(@RequestBody BodyRequest request) {
            return "ok";
        }

        @GetMapping("/test/unexpected")
        String unexpected() {
            throw new IllegalStateException("예상 못한 오류");
        }

        @GetMapping("/test/business-message")
        String businessWithMessage() {
            throw new BusinessException(ErrorCode.VALIDATION_FAILED, "필수 약관에 모두 동의해 주세요.");
        }

        @PostMapping("/test/validated")
        String validated(@Valid @RequestBody ValidatedRequest request) {
            return "ok";
        }

        @PostMapping("/test/date")
        String date(@RequestBody DateRequest request) {
            return "ok";
        }

        @GetMapping("/test/redis-down")
        String redisDown() {
            throw new RedisConnectionFailureException("Unable to connect to Redis");
        }

        @GetMapping("/test/redis-timeout")
        String redisTimeout() {
            throw new QueryTimeoutException("Redis command timed out");
        }

        @GetMapping("/test/param")
        String param(@RequestParam String q, @RequestParam(required = false) Long cursor) {
            return "ok";
        }

        @GetMapping("/test/path/{id}")
        String path(@PathVariable Long id) {
            return "ok";
        }
    }

    record BodyRequest(String text) {
    }

    record DateRequest(java.time.LocalDate day) {
    }

    record ValidatedRequest(@NotBlank(message = "텍스트를 입력해 주세요.") String text) {
    }

    @Test
    void redisConnectionFailure_returns_503_serviceUnavailable() throws Exception {
        mockMvc.perform(get("/test/redis-down"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value("SERVICE_UNAVAILABLE"))
                .andExpect(jsonPath("$.message").value("잠시 후 다시 시도해 주세요."));
    }

    @Test
    void storageTimeout_returns_503_serviceUnavailable() throws Exception {
        mockMvc.perform(get("/test/redis-timeout"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value("SERVICE_UNAVAILABLE"));
    }

    @Test
    void invalidDateFormat_returns_400_validationFailed_withReason() throws Exception {
        // 날짜 값만 형식이 틀리면 사용자가 고칠 수 있도록 사유를 알려 준다
        mockMvc.perform(post("/test/date")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"day\": \"2001-13-01\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.message").value("날짜 형식이 올바르지 않습니다. YYYY-MM-DD 형식으로 입력해 주세요."));
    }

    @Test
    void validRequest_returns_200() throws Exception {
        mockMvc.perform(post("/test/body")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"text\": \"hi\"}"))
                .andExpect(status().isOk());
    }

    @Test
    void businessException_returns_errorCode_status_and_body() throws Exception {
        mockMvc.perform(get("/test/business"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("NOT_FOUND"))
                .andExpect(jsonPath("$.message").value(ErrorCode.NOT_FOUND.getMessage()));
    }

    @Test
    void brokenJson_returns_400_invalidRequest() throws Exception {
        mockMvc.perform(post("/test/body")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"text\": "))   // 닫히지 않은 JSON
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
    }

    @Test
    void missingRequiredParam_returns_400_invalidRequest() throws Exception {
        mockMvc.perform(get("/test/param"))   // 필수 q 없음
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
    }

    @Test
    void nonNumericParam_returns_400_invalidRequest() throws Exception {
        mockMvc.perform(get("/test/param").param("q", "빵").param("cursor", "abc"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
    }

    @Test
    void nonNumericPathVariable_returns_400_invalidRequest() throws Exception {
        mockMvc.perform(get("/test/path/abc"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
    }

    @Test
    void unknownPath_returns_404_notFound() throws Exception {
        mockMvc.perform(get("/no-such-path"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("NOT_FOUND"));
    }

    @Test
    void unexpectedException_returns_500_internalError() throws Exception {
        mockMvc.perform(get("/test/unexpected"))
                .andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.code").value("INTERNAL_ERROR"));
    }

    @Test
    void businessException_withMessage_returns_custom_message() throws Exception {
        mockMvc.perform(get("/test/business-message"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.message").value("필수 약관에 모두 동의해 주세요."));
    }

    @Test
    void invalidField_returns_400_validationFailed_with_dto_message() throws Exception {
        mockMvc.perform(post("/test/validated")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"text\": \"\"}"))   // 빈 문자열 → @NotBlank 위반
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.message").value("텍스트를 입력해 주세요."));
    }
}
