package com.peachfive.peachtalk.subscription;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.peachfive.peachtalk.subscription.config.BillingKeyConfig;
import com.peachfive.peachtalk.subscription.config.BillingKeyProperties;
import java.util.Base64;
import javax.crypto.SecretKey;
import org.junit.jupiter.api.Test;

// 빌링키 암호화 키 검증 (스프링 없이 단위 테스트)
class BillingKeyConfigTest {

    private final BillingKeyConfig config = new BillingKeyConfig();

    private static String base64OfBytes(int length) {
        return Base64.getEncoder().encodeToString(new byte[length]);
    }

    @Test
    void validKey_becomesAes256Key() {
        SecretKey key = config.billingKeySecretKey(new BillingKeyProperties(base64OfBytes(32)));

        assertThat(key.getAlgorithm()).isEqualTo("AES");
        assertThat(key.getEncoded()).hasSize(32);
    }

    @Test
    void emptyKey_failsStartup() {
        assertThatThrownBy(() -> config.billingKeySecretKey(new BillingKeyProperties("")))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("BILLING_KEY_SECRET");
        assertThatThrownBy(() -> config.billingKeySecretKey(new BillingKeyProperties(null)))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void notBase64_failsStartup() {
        assertThatThrownBy(() -> config.billingKeySecretKey(new BillingKeyProperties("not-base64!!")))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("Base64");
    }

    @Test
    void wrongLength_failsStartup() {
        // AES-128 길이(16바이트)도 받지 않는다
        assertThatThrownBy(() -> config.billingKeySecretKey(new BillingKeyProperties(base64OfBytes(16))))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("32바이트");
    }

    @Test
    void errorMessage_doesNotContainKeyValue() {
        String wrongKey = base64OfBytes(16);

        assertThatThrownBy(() -> config.billingKeySecretKey(new BillingKeyProperties(wrongKey)))
                .message().doesNotContain(wrongKey);
        assertThat(new BillingKeyProperties(wrongKey).toString()).doesNotContain(wrongKey);
    }
}
