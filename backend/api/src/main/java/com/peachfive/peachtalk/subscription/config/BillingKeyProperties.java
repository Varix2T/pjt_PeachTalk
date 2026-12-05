package com.peachfive.peachtalk.subscription.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

// application.properties의 peachtalk.billing.* 값을 담는다
// keySecret: 빌링키 암호화 키 (32바이트를 Base64로 적은 값, AES-256)
@ConfigurationProperties("peachtalk.billing")
public record BillingKeyProperties(String keySecret) {

    // 키 값이 로그·오류 메시지에 찍히지 않도록 가린다
    @Override
    public String toString() {
        return "BillingKeyProperties[keySecret=****]";
    }
}
