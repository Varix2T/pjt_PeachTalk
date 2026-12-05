package com.peachfive.peachtalk.common.config;

import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

// 주기 작업(@Scheduled)을 켠다. 앱 전체에 적용되므로 특정 기능 설정과 묶지 않고 항상 켜 둔다
// 작업을 끄고 켜는 건 작업마다 자기 설정으로 한다 (예: 자동 갱신은 peachtalk.renewal.enabled)
// 스케줄러 스레드 수는 spring.task.scheduling.pool.size (application.properties)
@Configuration
@EnableScheduling
public class SchedulingConfig {
}
