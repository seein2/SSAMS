package com.ssams.global.config;

import org.springframework.boot.web.server.MimeMappings;
import org.springframework.boot.web.server.WebServerFactoryCustomizer;
import org.springframework.boot.web.server.servlet.ConfigurableServletWebServerFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.CacheControl;
import org.springframework.web.servlet.config.annotation.ResourceHandlerRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;
import org.springframework.web.servlet.resource.ResourceUrlEncodingFilter;
import org.springframework.web.servlet.resource.VersionResourceResolver;

import java.time.Duration;
import java.util.Map;

@Configuration(proxyBeanMethods = false)
public class WebAppResourceConfig implements WebMvcConfigurer {

    @Override
    public void addResourceHandlers(ResourceHandlerRegistry registry) {
        // 고정 주소는 사용 전에 재검증한다. 로고는 HTML에서 내용 해시가 붙은 주소로 변환한다.
        registry.addResourceHandler(
                        "/manifest.webmanifest",
                        "/service-worker.js",
                        "/images/gu-logo.png",
                        "/images/app-icon-192.png",
                        "/images/app-icon-512.png",
                        "/images/app-icon-maskable-512.png",
                        "/images/apple-touch-icon.png")
                .addResourceLocations("classpath:/static/")
                .setCacheControl(CacheControl.noCache());

        // 로고 내용이 바뀌면 주소도 바뀌므로 페이지 이동마다 다운로드하거나 재검증할 필요가 없다.
        registry.addResourceHandler("/images/gu-logo*.png")
                .addResourceLocations("classpath:/static/images/")
                .setCacheControl(CacheControl.maxAge(Duration.ofDays(365)).cachePublic().immutable())
                .resourceChain(true)
                .addResolver(new VersionResourceResolver().addContentVersionStrategy("/**"));
    }

    @Bean
    ResourceUrlEncodingFilter resourceUrlEncodingFilter() {
        return new ResourceUrlEncodingFilter();
    }

    @Bean
    WebServerFactoryCustomizer<ConfigurableServletWebServerFactory> webAppMimeMappings() {
        return factory -> factory.addMimeMappings(new MimeMappings(
                Map.of("webmanifest", "application/manifest+json")));
    }
}
