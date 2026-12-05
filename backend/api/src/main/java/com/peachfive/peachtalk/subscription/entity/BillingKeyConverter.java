package com.peachfive.peachtalk.subscription.entity;

import com.peachfive.peachtalk.subscription.config.BillingKeyConfig;
import jakarta.persistence.AttributeConverter;
import jakarta.persistence.Converter;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Base64;
import javax.crypto.Cipher;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Component;

/**
 * 빌링키를 DB에 저장할 때 암호화하고, 읽을 때 복호화한다 (AES-256-GCM).
 * 엔티티 필드에 @Convert(converter = BillingKeyConverter.class)로 붙인다.
 *
 * 저장 형식: Base64( IV 12바이트 + 암호문 + 인증 태그 16바이트 )
 * - 저장할 때마다 IV를 새로 만들어서 같은 빌링키도 매번 다른 값이 된다
 * - DB 값이 바뀌면 인증 태그 검증에서 복호화가 실패한다
 * - 오류 메시지·로그에 빌링키 원문과 DB 값을 넣지 않는다
 *
 * 스프링 빈이라 키를 주입받는다 (Spring Boot가 Hibernate에 스프링 빈을 쓰도록 연결해 준다)
 */
@Component
@Converter
public class BillingKeyConverter implements AttributeConverter<String, String> {

    private static final String TRANSFORMATION = "AES/GCM/NoPadding";
    private static final int IV_BYTES = 12;
    private static final int TAG_BITS = 128;
    private static final int TAG_BYTES = TAG_BITS / 8;

    private final SecretKey key;
    private final SecureRandom random = new SecureRandom();

    public BillingKeyConverter(@Qualifier(BillingKeyConfig.SECRET_KEY_BEAN) SecretKey key) {
        this.key = key;
    }

    @Override
    public String convertToDatabaseColumn(String plain) {
        if (plain == null) {
            return null;
        }
        try {
            byte[] iv = new byte[IV_BYTES];
            random.nextBytes(iv);
            Cipher cipher = Cipher.getInstance(TRANSFORMATION);
            cipher.init(Cipher.ENCRYPT_MODE, key, new GCMParameterSpec(TAG_BITS, iv));
            byte[] encrypted = cipher.doFinal(plain.getBytes(StandardCharsets.UTF_8));
            byte[] stored = ByteBuffer.allocate(IV_BYTES + encrypted.length).put(iv).put(encrypted).array();
            return Base64.getEncoder().encodeToString(stored);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("빌링키를 암호화하지 못했습니다.", e);
        }
    }

    @Override
    public String convertToEntityAttribute(String stored) {
        if (stored == null) {
            return null;
        }
        try {
            byte[] bytes = Base64.getDecoder().decode(stored);
            if (bytes.length < IV_BYTES + TAG_BYTES) {
                throw new IllegalStateException("빌링키를 복호화하지 못했습니다. 저장된 값의 형식이 올바르지 않습니다.");
            }
            Cipher cipher = Cipher.getInstance(TRANSFORMATION);
            cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(TAG_BITS, bytes, 0, IV_BYTES));
            byte[] plain = cipher.doFinal(bytes, IV_BYTES, bytes.length - IV_BYTES);
            return new String(plain, StandardCharsets.UTF_8);
        } catch (IllegalArgumentException e) {
            // Base64가 아님
            throw new IllegalStateException("빌링키를 복호화하지 못했습니다. 저장된 값의 형식이 올바르지 않습니다.");
        } catch (GeneralSecurityException e) {
            // 키가 다르거나 값이 바뀜 (인증 태그 불일치)
            throw new IllegalStateException("빌링키를 복호화하지 못했습니다. 키가 다르거나 저장된 값이 바뀌었습니다.");
        }
    }
}
