package com.peachfive.peachtalk.common;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Clock;
import java.time.ZoneId;
import javax.crypto.SecretKey;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;

// 앱을 띄웠을 때 시계와 빌링키 암호화 키가 준비되는지 확인한다 (local 프로필: 개발용 고정 키)
@SpringBootTest
class ClockConfigTest {

    @Autowired private Clock clock;
    @Autowired @Qualifier("billingKeySecretKey") private SecretKey billingKeySecretKey;

    @Test
    void clock_usesKoreaTime() {
        assertThat(clock.getZone()).isEqualTo(ZoneId.of("Asia/Seoul"));
    }

    @Test
    void localProfile_loadsDevBillingKey() {
        assertThat(billingKeySecretKey.getEncoded()).hasSize(32);
    }
}
