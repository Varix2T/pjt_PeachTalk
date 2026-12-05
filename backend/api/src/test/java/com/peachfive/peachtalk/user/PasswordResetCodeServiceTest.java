package com.peachfive.peachtalk.user;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.peachfive.peachtalk.common.exception.BusinessException;
import com.peachfive.peachtalk.common.exception.ErrorCode;
import com.peachfive.peachtalk.user.service.PasswordResetCodeService;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.redis.core.StringRedisTemplate;

// 비밀번호 재설정 인증 코드 저장소 (S15P31C109-112)를 로컬 Redis로 확인한다
// 이메일은 테스트마다 새로 만들고, 끝나면 이 이메일의 키를 모두 지운다
@SpringBootTest
class PasswordResetCodeServiceTest {

    @Autowired private PasswordResetCodeService codeService;
    @Autowired private StringRedisTemplate redisTemplate;

    private String email;

    @BeforeEach
    void createEmail() {
        email = "reset-" + UUID.randomUUID().toString().substring(0, 8) + "@example.com";
    }

    @AfterEach
    void deleteKeys() {
        redisTemplate.delete(keysOf(email));
    }

    private List<String> keysOf(String email) {
        String emailKey = emailKeyOf(email);
        return List.of("pwreset:code:" + emailKey, "pwreset:cooldown:" + emailKey, "pwreset:daily:" + emailKey);
    }

    // 서비스와 같은 규칙(소문자·공백 제거 후 SHA-256)으로 키를 찾는다. 키 형식이 바뀌면 이 테스트가 먼저 깨진다
    private static String emailKeyOf(String email) {
        try {
            var method = PasswordResetCodeService.class.getDeclaredMethod("emailKey", String.class);
            method.setAccessible(true);
            return (String) method.invoke(null, email);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    private static ErrorCode errorCodeOf(Throwable e) {
        return ((BusinessException) e).getErrorCode();
    }

    private void assertInvalidCode(String email, String code) {
        assertThatThrownBy(() -> codeService.verifyAndConsume(email, code))
                .isInstanceOf(BusinessException.class)
                .satisfies(e -> assertThat(errorCodeOf(e)).isEqualTo(ErrorCode.INVALID_RESET_CODE));
    }

    private static String wrongCodeOf(String code) {
        return code.equals("000000") ? "000001" : "000000";
    }

    // ===== 코드 발급·확인 =====

    @Test
    void issuedCode_isSixDigits_andPassesOnce() {
        String code = codeService.issue(email);

        assertThat(code).matches("\\d{6}");
        assertThatCode(() -> codeService.verifyAndConsume(email, code)).doesNotThrowAnyException();
        // 한 번 쓴 코드는 다시 쓸 수 없다
        assertInvalidCode(email, code);
    }

    @Test
    void withoutIssuedCode_isInvalid() {
        // 요청하지 않았거나, 만료되어 Redis가 지운 경우
        assertInvalidCode(email, "123456");
        // 확인만 해서는 키가 생기지 않는다 (TTL 없는 키가 남지 않게)
        assertThat(redisTemplate.hasKey(keysOf(email).get(0))).isFalse();
    }

    @Test
    void wrongCode_isInvalid_butCorrectCodeStillPasses() {
        String code = codeService.issue(email);

        assertInvalidCode(email, wrongCodeOf(code));

        assertThatCode(() -> codeService.verifyAndConsume(email, code)).doesNotThrowAnyException();
    }

    @Test
    void afterFiveWrongAttempts_correctCodeIsRejected() {
        String code = codeService.issue(email);

        for (int i = 0; i < 5; i++) {
            assertInvalidCode(email, wrongCodeOf(code));
        }

        assertInvalidCode(email, code);
    }

    @Test
    void fourWrongAttempts_thenCorrectCodePasses() {
        String code = codeService.issue(email);

        for (int i = 0; i < 4; i++) {
            assertInvalidCode(email, wrongCodeOf(code));
        }

        assertThatCode(() -> codeService.verifyAndConsume(email, code)).doesNotThrowAnyException();
    }

    @Test
    void newCode_replacesOldCode_andResetsAttempts() {
        String oldCode = codeService.issue(email);
        for (int i = 0; i < 4; i++) {
            assertInvalidCode(email, wrongCodeOf(oldCode));
        }

        String newCode = codeService.issue(email);

        if (!newCode.equals(oldCode)) {
            assertInvalidCode(email, oldCode);   // 이전 코드는 못 쓴다 (이 확인도 1번 틀린 것으로 센다)
        }
        assertThatCode(() -> codeService.verifyAndConsume(email, newCode)).doesNotThrowAnyException();
    }

    @Test
    void emailIsCaseAndSpaceInsensitive() {
        String code = codeService.issue("  " + email.toUpperCase() + " ");

        assertThatCode(() -> codeService.verifyAndConsume(email, code)).doesNotThrowAnyException();
    }

    @Test
    void sameCodeAtSameTime_onlyOneRequestPasses() throws Exception {
        String code = codeService.issue(email);
        int requests = 10;
        ExecutorService executor = Executors.newFixedThreadPool(requests);
        try {
            List<Callable<Boolean>> tasks = new ArrayList<>();
            for (int i = 0; i < requests; i++) {
                tasks.add(() -> {
                    try {
                        codeService.verifyAndConsume(email, code);
                        return true;
                    } catch (BusinessException e) {
                        return false;
                    }
                });
            }
            long passed = 0;
            for (Future<Boolean> result : executor.invokeAll(tasks)) {
                if (result.get()) {
                    passed++;
                }
            }
            assertThat(passed).isEqualTo(1);
        } finally {
            executor.shutdownNow();
        }
    }

    // ===== Redis에 저장되는 모양 =====

    @Test
    void storedCode_hasTenMinuteTtl_andNoRawEmailOrCode() {
        String code = codeService.issue(email);
        String codeKey = keysOf(email).get(0);

        Long ttlSeconds = redisTemplate.getExpire(codeKey, TimeUnit.SECONDS);
        assertThat(ttlSeconds).isBetween(Duration.ofMinutes(10).toSeconds() - 5, Duration.ofMinutes(10).toSeconds());
        assertThat(codeKey).doesNotContain(email);
        Map<Object, Object> stored = redisTemplate.opsForHash().entries(codeKey);
        assertThat(stored).containsEntry("attempts", "0");
        assertThat(stored.get("hash").toString()).doesNotContain(code).hasSize(64);
    }

    // ===== 요청 제한 =====

    @Test
    void requestAgainWithin60Seconds_is429() {
        codeService.acquireRequestSlot(email);

        assertThatThrownBy(() -> codeService.acquireRequestSlot(email))
                .isInstanceOf(BusinessException.class)
                .satisfies(e -> assertThat(errorCodeOf(e)).isEqualTo(ErrorCode.PASSWORD_RESET_TOO_MANY_REQUESTS));
        Long cooldownTtl = redisTemplate.getExpire(keysOf(email).get(1), TimeUnit.SECONDS);
        assertThat(cooldownTtl).isBetween(55L, 60L);
    }

    @Test
    void sixthRequestInADay_is429() {
        String cooldownKey = keysOf(email).get(1);
        for (int i = 0; i < 5; i++) {
            assertThatCode(() -> codeService.acquireRequestSlot(email)).doesNotThrowAnyException();
            redisTemplate.delete(cooldownKey);   // 60초가 지난 것처럼
        }

        assertThatThrownBy(() -> codeService.acquireRequestSlot(email))
                .isInstanceOf(BusinessException.class)
                .satisfies(e -> assertThat(errorCodeOf(e)).isEqualTo(ErrorCode.PASSWORD_RESET_TOO_MANY_REQUESTS));
        // 하루 요청 수는 한국 시간 다음 날 0시에 지워진다
        Long dailyTtl = redisTemplate.getExpire(keysOf(email).get(2), TimeUnit.SECONDS);
        assertThat(dailyTtl).isPositive().isLessThanOrEqualTo(Duration.ofDays(1).toSeconds());
    }

    @Test
    void requestLimit_isPerEmail() {
        codeService.acquireRequestSlot(email);
        String otherEmail = "other-" + email;
        try {
            assertThatCode(() -> codeService.acquireRequestSlot(otherEmail)).doesNotThrowAnyException();
        } finally {
            redisTemplate.delete(keysOf(otherEmail));
        }
    }
}
