package com.ssams.global.config;

import org.springframework.boot.web.server.MimeMappings;
import org.springframework.boot.web.server.WebServerFactoryCustomizer;
import org.springframework.boot.web.server.servlet.ConfigurableServletWebServerFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.CacheControl;
import org.springframework.web.servlet.config.annotation.ResourceHandlerRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

import java.util.Map;

@Configuration(proxyBeanMethods = false)
public class WebAppResourceConfig implements WebMvcConfigurer {

    @Override
    public void addResourceHandlers(ResourceHandlerRegistry registry) {
        // 설치 정보와 아이콘은 저장하더라도 사용 전에 재검증한다. 민감 HTML의 no-store는 유지한다.
        registry.addResourceHandler(
                        "/manifest.webmanifest",
                        "/images/app-icon-192.png",
                        "/images/app-icon-512.png",
                        "/images/app-icon-maskable-512.png",
                        "/images/apple-touch-icon.png")
                .addResourceLocations("classpath:/static/")
                .setCacheControl(CacheControl.noCache());
    }

    @Bean
    WebServerFactoryCustomizer<ConfigurableServletWebServerFactory> webAppMimeMappings() {
        return factory -> factory.addMimeMappings(new MimeMappings(
                Map.of("webmanifest", "application/manifest+json")));
    }
}
