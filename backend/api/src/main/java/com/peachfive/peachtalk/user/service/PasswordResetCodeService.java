package com.peachfive.peachtalk.user.service;

import com.peachfive.peachtalk.common.exception.BusinessException;
import com.peachfive.peachtalk.common.exception.ErrorCode;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.ZonedDateTime;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.stereotype.Service;

// 비밀번호 재설정 인증 코드 저장소 (Redis, S15P31C109-112)
//
// 키 (이메일은 소문자로 바꾸고 앞뒤 공백을 지운 뒤 SHA-256 해시로 넣는다. Redis에 메일 주소를 그대로 남기지 않는다)
// - pwreset:code:{이메일 해시}      해시 { hash: 코드 해시, attempts: 틀린 횟수 }   TTL: code-ttl(10분)
// - pwreset:cooldown:{이메일 해시}  "1"                                         TTL: resend-interval(60초)
// - pwreset:daily:{이메일 해시}     오늘 요청 수                                  TTL: 한국 시간 다음 날 0시까지
//
// 규칙
// - 코드는 6자리 숫자. 원문은 저장하지 않고 해시만 저장한다
// - 새로 만들면 이전 코드를 덮어쓴다 (이전 코드는 바로 못 쓴다)
// - 확인은 Redis 스크립트 하나로 처리한다: 동시에 여러 번 확인해도 틀린 횟수가 정확히 세어지고, 맞는 코드는 한 요청만 성공한다
// - max-attempts번 틀리면 코드를 지운다 (맞는 코드를 넣어도 다시 요청해야 한다)
// - 요청 제한(60초 1번·하루 5번)은 가입 여부와 상관없이 이메일마다 똑같이 적용한다 (응답으로 가입 여부가 드러나지 않게)
// - Redis에 접속하지 못하면 예외가 그대로 올라가 503 SERVICE_UNAVAILABLE이 된다 (GlobalExceptionHandler)
@Service
public class PasswordResetCodeService {

    static final String CODE_KEY_PREFIX = "pwreset:code:";
    static final String COOLDOWN_KEY_PREFIX = "pwreset:cooldown:";
    static final String DAILY_KEY_PREFIX = "pwreset:daily:";

    private static final int CODE_BOUND = 1_000_000;   // 000000 ~ 999999

    // 코드 저장: 이전 코드를 지우고 새 코드(해시·틀린 횟수 0)를 유효시간과 함께 저장
    private static final RedisScript<Long> SAVE_SCRIPT = new DefaultRedisScript<>("""
            redis.call('DEL', KEYS[1])
            redis.call('HSET', KEYS[1], 'hash', ARGV[1], 'attempts', 0)
            redis.call('PEXPIRE', KEYS[1], ARGV[2])
            return 1
            """, Long.class);

    // 코드 확인. 결과: 1 맞음(코드 지움) / 0 틀림 / -1 코드 없음(만료·이미 씀·요청 안 함) / -2 틀린 횟수 초과(코드 지움)
    // 비교하기 전에 시도 횟수를 먼저 올려, 동시에 여러 요청이 와도 max-attempts번까지만 비교한다
    // 키가 없으면 아무것도 만들지 않는다 (HINCRBY가 TTL 없는 키를 만들지 않게)
    private static final RedisScript<Long> VERIFY_SCRIPT = new DefaultRedisScript<>("""
            local stored = redis.call('HGET', KEYS[1], 'hash')
            if not stored then return -1 end
            local attempts = redis.call('HINCRBY', KEYS[1], 'attempts', 1)
            local max = tonumber(ARGV[2])
            if attempts > max then
              redis.call('DEL', KEYS[1])
              return -2
            end
            if stored == ARGV[1] then
              redis.call('DEL', KEYS[1])
              return 1
            end
            if attempts >= max then redis.call('DEL', KEYS[1]) end
            return 0
            """, Long.class);

    // 오늘 요청 수를 1 올리고, 처음 올린 경우에만 다음 날 0시에 지워지게 한다. 올린 뒤의 값을 돌려준다
    private static final RedisScript<Long> DAILY_COUNT_SCRIPT = new DefaultRedisScript<>("""
            local count = redis.call('INCR', KEYS[1])
            if count == 1 then redis.call('PEXPIREAT', KEYS[1], ARGV[1]) end
            return count
            """, Long.class);

    private final StringRedisTemplate redisTemplate;
    private final Clock clock;
    private final SecureRandom random = new SecureRandom();
    private final Duration codeTtl;
    private final int maxAttempts;
    private final Duration resendInterval;
    private final int dailyLimit;

    public PasswordResetCodeService(StringRedisTemplate redisTemplate, Clock clock,
                                    @Value("${peachtalk.password-reset.code-ttl}") Duration codeTtl,
                                    @Value("${peachtalk.password-reset.max-attempts}") int maxAttempts,
                                    @Value("${peachtalk.password-reset.resend-interval}") Duration resendInterval,
                                    @Value("${peachtalk.password-reset.daily-limit}") int dailyLimit) {
        this.redisTemplate = redisTemplate;
        this.clock = clock;
        this.codeTtl = codeTtl;
        this.maxAttempts = maxAttempts;
        this.resendInterval = resendInterval;
        this.dailyLimit = dailyLimit;
    }

    // 코드 요청 제한 확인. 통과하면 이번 요청을 센다
    // 60초 안에 다시 요청했거나 오늘 daily-limit번을 넘으면 429 PASSWORD_RESET_TOO_MANY_REQUESTS
    // 가입 여부를 확인하기 전에 부른다
    public void acquireRequestSlot(String email) {
        String emailKey = emailKey(email);
        Boolean firstInInterval = redisTemplate.opsForValue()
                .setIfAbsent(COOLDOWN_KEY_PREFIX + emailKey, "1", resendInterval);
        if (!Boolean.TRUE.equals(firstInInterval)) {
            throw new BusinessException(ErrorCode.PASSWORD_RESET_TOO_MANY_REQUESTS);
        }
        Long todayCount = redisTemplate.execute(DAILY_COUNT_SCRIPT, List.of(DAILY_KEY_PREFIX + emailKey),
                String.valueOf(nextMidnightEpochMillis()));
        if (todayCount == null || todayCount > dailyLimit) {
            throw new BusinessException(ErrorCode.PASSWORD_RESET_TOO_MANY_REQUESTS);
        }
    }

    // 새 코드를 만들어 저장하고 원문을 돌려준다 (메일로 보낼 값). 이전 코드는 바로 못 쓴다
    public String issue(String email) {
        String code = String.format("%06d", random.nextInt(CODE_BOUND));
        String emailKey = emailKey(email);
        redisTemplate.execute(SAVE_SCRIPT, List.of(CODE_KEY_PREFIX + emailKey),
                codeHash(emailKey, code), String.valueOf(codeTtl.toMillis()));
        return code;
    }

    // 코드를 확인하고, 맞으면 지운다 (한 번만 쓸 수 있음)
    // 틀림·만료·이미 씀·횟수 초과는 모두 400 INVALID_RESET_CODE
    public void verifyAndConsume(String email, String code) {
        String emailKey = emailKey(email);
        Long result = redisTemplate.execute(VERIFY_SCRIPT, List.of(CODE_KEY_PREFIX + emailKey),
                codeHash(emailKey, code), String.valueOf(maxAttempts));
        if (result == null || result != 1L) {
            throw new BusinessException(ErrorCode.INVALID_RESET_CODE);
        }
    }

    // 한국 시간 다음 날 0시 (하루 요청 수가 지워지는 시각)
    private long nextMidnightEpochMillis() {
        ZonedDateTime now = ZonedDateTime.now(clock);
        return now.toLocalDate().plusDays(1).atStartOfDay(clock.getZone()).toInstant().toEpochMilli();
    }

    // 이메일은 가입·로그인처럼 대소문자를 구분하지 않는다
    static String emailKey(String email) {
        return sha256(email.strip().toLowerCase(Locale.ROOT));
    }

    // 코드 해시. 이메일 해시를 섞어 같은 코드라도 이메일마다 다른 값이 된다
    private static String codeHash(String emailKey, String code) {
        return sha256(emailKey + ":" + code);
    }

    private static String sha256(String value) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256을 쓸 수 없습니다.", e);
        }
    }
}
