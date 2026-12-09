package com.ssams.analytics.web;

import com.ssams.account.domain.UserRole;
import com.ssams.analytics.application.PageViewService;
import com.ssams.auth.security.SsamsPrincipal;
import jakarta.servlet.DispatcherType;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.security.core.Authentication;
import org.springframework.util.StringUtils;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.HandlerMapping;
import org.springframework.web.servlet.handler.MappedInterceptor;

import java.util.Map;

@Configuration(proxyBeanMethods = false)
public class PageViewWebConfiguration {

    private static final Logger log = LoggerFactory.getLogger(PageViewWebConfiguration.class);

    private static final Map<String, String> SCREEN_CODES = Map.of(
            "/parent/children/{childId}", "parent_home",
            "/parent/children/{childId}/schedule", "parent_schedule",
            "/parent/children/{childId}/records", "parent_records",
            "/parent/children/{childId}/notices", "parent_notices",
            "/parent/children/{childId}/notices/{noticeId}", "parent_notice_detail",
            "/settings", "parent_settings"
    );

    @Bean
    MappedInterceptor pageViewInterceptor(PageViewService pageViews) {
        return new MappedInterceptor(SCREEN_CODES.keySet().toArray(String[]::new), new HandlerInterceptor() {
            @Override
            public void afterCompletion(
                    HttpServletRequest request,
                    HttpServletResponse response,
                    Object handler,
                    @Nullable Exception exception
            ) {
                if (exception != null
                        || request.getDispatcherType() != DispatcherType.REQUEST
                        || !HttpMethod.GET.matches(request.getMethod())
                        || response.getStatus() != HttpServletResponse.SC_OK
                        || !StringUtils.startsWithIgnoreCase(response.getContentType(), MediaType.TEXT_HTML_VALUE)) {
                    return;
                }

                if (!(request.getUserPrincipal() instanceof Authentication authentication)
                        || !(authentication.getPrincipal() instanceof SsamsPrincipal principal)
                        || principal.getRole() != UserRole.PARENT
                        || !(request.getAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE) instanceof String pattern)) {
                    return;
                }

                String screenCode = SCREEN_CODES.get(pattern);
                if (screenCode == null) {
                    return;
                }

                try {
                    pageViews.recordPageView(principal.getUserId(), screenCode);
                } catch (RuntimeException exceptionOnSave) {
                    log.warn("화면 조회 저장 실패. screenCode={}", screenCode, exceptionOnSave);
                }
            }
        });
    }
}
