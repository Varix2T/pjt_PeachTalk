package com.peachfive.peachtalk.common.config;

import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

// 주기 작업(@Scheduled)을 켠다. 잡은 서버가 뜰 때가 아니라 스케줄러가 때맞춰 실행한다 (spring.batch.job.enabled=false)
// 작업을 끄고 켜는 건 작업마다 자기 설정으로 한다 (예: 스캔 잡은 peachtalk.proactive.scan-cron, "-"면 꺼짐)
// 스케줄러 스레드가 살아 있어 배치 서버는 종료하지 않고 상주한다
@Configuration
@EnableScheduling
public class SchedulingConfig {
}
