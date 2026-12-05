package com.peachfive.peachtalk.subscription;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.peachfive.peachtalk.subscription.entity.BillingKeyConverter;
import java.security.SecureRandom;
import java.util.Base64;
import javax.crypto.SecretKey;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.Test;

// 빌링키 암호화 변환기 (스프링 없이 단위 테스트)
class BillingKeyConverterTest {

    // 테스트용 빌링키 형식의 값 (실제 키 아님)
    private static final String BILLING_KEY = "test-billing-key-Z2V0LXRoZS1rZXk";

    private static SecretKey randomKey() {
        byte[] bytes = new byte[32];
        new SecureRandom().nextBytes(bytes);
        return new SecretKeySpec(bytes, "AES");
    }

    private final BillingKeyConverter converter = new BillingKeyConverter(randomKey());

    @Test
    void encryptThenDecrypt_returnsOriginal() {
        String stored = converter.convertToDatabaseColumn(BILLING_KEY);

        assertThat(converter.convertToEntityAttribute(stored)).isEqualTo(BILLING_KEY);
    }

    @Test
    void storedValue_doesNotContainOriginal() {
        String stored = converter.convertToDatabaseColumn(BILLING_KEY);

        assertThat(stored).doesNotContain(BILLING_KEY);
        // IV 12 + 원문 + 태그 16 바이트
        assertThat(Base64.getDecoder().decode(stored)).hasSize(12 + BILLING_KEY.length() + 16);
    }

    @Test
    void sameValue_isStoredDifferentlyEachTime() {
        String first = converter.convertToDatabaseColumn(BILLING_KEY);
        String second = converter.convertToDatabaseColumn(BILLING_KEY);

        assertThat(first).isNotEqualTo(second);
        assertThat(converter.convertToEntityAttribute(first)).isEqualTo(BILLING_KEY);
        assertThat(converter.convertToEntityAttribute(second)).isEqualTo(BILLING_KEY);
    }

    @Test
    void null_staysNull() {
        assertThat(converter.convertToDatabaseColumn(null)).isNull();
        assertThat(converter.convertToEntityAttribute(null)).isNull();
    }

    @Test
    void tamperedValue_failsToDecrypt() {
        byte[] bytes = Base64.getDecoder().decode(converter.convertToDatabaseColumn(BILLING_KEY));
        bytes[bytes.length - 1] ^= 1;   // 마지막 바이트 하나만 바꾼다
        String tampered = Base64.getEncoder().encodeToString(bytes);

        assertThatThrownBy(() -> converter.convertToEntityAttribute(tampered))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("복호화하지 못했습니다");
    }

    @Test
    void differentKey_failsToDecrypt() {
        String stored = converter.convertToDatabaseColumn(BILLING_KEY);
        BillingKeyConverter otherKey = new BillingKeyConverter(randomKey());

        assertThatThrownBy(() -> otherKey.convertToEntityAttribute(stored))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void malformedValue_failsToDecrypt() {
        assertThatThrownBy(() -> converter.convertToEntityAttribute("not-base64!!"))
                .isInstanceOf(IllegalStateException.class);
        // Base64지만 IV·태그 길이보다 짧음
        assertThatThrownBy(() -> converter.convertToEntityAttribute(Base64.getEncoder().encodeToString(new byte[10])))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void errorMessage_doesNotContainStoredValue() {
        String stored = new BillingKeyConverter(randomKey()).convertToDatabaseColumn(BILLING_KEY);

        assertThatThrownBy(() -> converter.convertToEntityAttribute(stored))
                .message().doesNotContain(stored).doesNotContain(BILLING_KEY);
    }
}
