package com.peachfive.peachtalk.common.config;

import java.time.Clock;
import java.time.ZoneId;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

// 서비스가 "지금 시각"을 얻는 시계. 한국 시간 기준
// OffsetDateTime.now() 대신 OffsetDateTime.now(clock)을 쓰면 테스트에서 시각을 바꿔 끼울 수 있다
@Configuration
public class ClockConfig {

    public static final ZoneId KST = ZoneId.of("Asia/Seoul");

    @Bean
    public Clock clock() {
        return Clock.system(KST);
    }
}
