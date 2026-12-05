package com.peachfive.peachtalk.common.security;

import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.X509EncodedKeySpec;
import java.util.Base64;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.util.StringUtils;

// RS256 서명용 키 쌍을 준비한다
// 키는 PEM 또는 PEM 본문(Base64 한 줄) 모두 받는다. 개인키는 PKCS#8, 공개키는 X.509 형식
@Configuration
@EnableConfigurationProperties(JwtProperties.class)
public class JwtKeyConfig {

    private static final Logger log = LoggerFactory.getLogger(JwtKeyConfig.class);

    @Bean
    public KeyPair jwtKeyPair(JwtProperties properties, Environment environment) {
        if (StringUtils.hasText(properties.privateKey()) && StringUtils.hasText(properties.publicKey())) {
            return new KeyPair(readPublicKey(properties.publicKey()), readPrivateKey(properties.privateKey()));
        }
        if (environment.matchesProfiles("local")) {
            log.warn("JWT 키가 없어 임시 키를 만듭니다 (local 전용). 앱을 재시작하면 기존 토큰은 쓸 수 없습니다.");
            return generateKeyPair();
        }
        // 서버에서 키를 빠뜨리면 아예 시작하지 않는다
        throw new IllegalStateException("JWT_PRIVATE_KEY, JWT_PUBLIC_KEY 환경변수가 필요합니다.");
    }

    private static KeyPair generateKeyPair() {
        try {
            KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
            generator.initialize(2048);
            return generator.generateKeyPair();
        } catch (Exception e) {
            throw new IllegalStateException("JWT 임시 키를 만들지 못했습니다.", e);
        }
    }

    private static PrivateKey readPrivateKey(String value) {
        try {
            return KeyFactory.getInstance("RSA").generatePrivate(new PKCS8EncodedKeySpec(decode(value)));
        } catch (Exception e) {
            throw new IllegalStateException("JWT_PRIVATE_KEY 형식이 올바르지 않습니다.", e);
        }
    }

    private static PublicKey readPublicKey(String value) {
        try {
            return KeyFactory.getInstance("RSA").generatePublic(new X509EncodedKeySpec(decode(value)));
        } catch (Exception e) {
            throw new IllegalStateException("JWT_PUBLIC_KEY 형식이 올바르지 않습니다.", e);
        }
    }

    // PEM 머리·꼬리 줄과 공백을 빼고 Base64 본문만 읽는다
    private static byte[] decode(String value) {
        String body = value.replaceAll("-----(BEGIN|END) [A-Z ]+-----", "").replaceAll("\\s", "");
        return Base64.getDecoder().decode(body);
    }
}
