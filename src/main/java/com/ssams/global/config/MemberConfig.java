package com.ssams.global.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.time.Clock;

@Configuration(proxyBeanMethods = false)
public class MemberConfig {

    @Bean
    Clock utcClock() {
        return Clock.systemUTC();
    }
}
