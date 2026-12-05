package com.peachfive.peachtalk.subscription.config;

import java.util.Base64;
import javax.crypto.SecretKey;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.util.StringUtils;

// 빌링키 암호화 키(BILLING_KEY_SECRET)를 읽어 AES 키로 만든다
// 키가 없거나 형식이 틀리면 앱이 시작하지 않는다 (서버에서 설정을 빠뜨리면 바로 드러나게)
// 오류 메시지에 키 값은 넣지 않는다
@Configuration
@EnableConfigurationProperties(BillingKeyProperties.class)
public class BillingKeyConfig {

    public static final String SECRET_KEY_BEAN = "billingKeySecretKey";

    private static final int KEY_BYTES = 32;   // AES-256

    @Bean(SECRET_KEY_BEAN)
    public SecretKey billingKeySecretKey(BillingKeyProperties properties) {
        return toSecretKey(properties.keySecret());
    }

    static SecretKey toSecretKey(String value) {
        if (!StringUtils.hasText(value)) {
            throw new IllegalStateException("BILLING_KEY_SECRET 환경변수가 필요합니다.");
        }
        byte[] bytes;
        try {
            bytes = Base64.getDecoder().decode(value.trim());
        } catch (IllegalArgumentException e) {
            throw new IllegalStateException("BILLING_KEY_SECRET은 Base64 형식이어야 합니다.");
        }
        if (bytes.length != KEY_BYTES) {
            throw new IllegalStateException(
                    "BILLING_KEY_SECRET은 " + KEY_BYTES + "바이트 키를 Base64로 적은 값이어야 합니다. (openssl rand -base64 32)");
        }
        return new SecretKeySpec(bytes, "AES");
    }
}
