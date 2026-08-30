package com.ssams.schedule.application;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

@Configuration(proxyBeanMethods = false)
@EnableScheduling
@EnableConfigurationProperties(OfficialHolidayProperties.class)
public class OfficialHolidayConfiguration {

    static final String SYNC_EXECUTOR = "officialHolidaySyncExecutor";

    @Bean(name = SYNC_EXECUTOR)
    ThreadPoolTaskExecutor officialHolidaySyncExecutor() {
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(1);
        executor.setMaxPoolSize(1);
        executor.setQueueCapacity(1);
        executor.setThreadNamePrefix("official-holiday-sync-");
        return executor;
    }
}
