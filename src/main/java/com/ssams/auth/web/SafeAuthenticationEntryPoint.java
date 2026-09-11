package com.ssams.auth.web;

import com.ssams.global.web.SafeHtmlNotFoundForwarder;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.security.web.authentication.LoginUrlAuthenticationEntryPoint;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@Component
public final class SafeAuthenticationEntryPoint implements AuthenticationEntryPoint {

    private static final String NOTICE_RETURN_PATH =
            SafeAuthenticationEntryPoint.class.getName() + ".NOTICE_RETURN_PATH";
    private static final Pattern NOTICE_DETAIL_PATH = Pattern.compile(
            "/parent/children/([1-9][0-9]{0,18})/notices/([1-9][0-9]{0,18})"
    );

    private final AuthenticationEntryPoint loginEntryPoint =
            new LoginUrlAuthenticationEntryPoint("/login");
    private final SafeHtmlNotFoundForwarder notFoundForwarder;

    public SafeAuthenticationEntryPoint(SafeHtmlNotFoundForwarder notFoundForwarder) {
        this.notFoundForwarder = notFoundForwarder;
    }

    @Override
    public void commence(
            HttpServletRequest request,
            HttpServletResponse response,
            AuthenticationException authenticationException
    ) throws IOException, ServletException {
        if (notFoundForwarder.forwardIfUnmappedNavigation(request, response)) {
            return;
        }
        String path = request.getRequestURI().substring(request.getContextPath().length());
        if ("GET".equals(request.getMethod()) && request.getQueryString() == null
                && isNoticeDetailPath(path)) {
            request.getSession(true).setAttribute(NOTICE_RETURN_PATH, path);
        }
        loginEntryPoint.commence(request, response, authenticationException);
    }

    // 전체 요청을 저장하지 않고 공지 상세 경로만 로그인 성공 시 한 번 사용한다.
    static String consumeNoticeReturnPath(HttpServletRequest request) {
        HttpSession session = request.getSession(false);
        if (session == null) {
            return null;
        }
        synchronized (session) {
            Object stored = session.getAttribute(NOTICE_RETURN_PATH);
            session.removeAttribute(NOTICE_RETURN_PATH);
            return stored instanceof String path && isNoticeDetailPath(path) ? path : null;
        }
    }

    private static boolean isNoticeDetailPath(String path) {
        Matcher matcher = NOTICE_DETAIL_PATH.matcher(path);
        if (!matcher.matches()) {
            return false;
        }
        try {
            return Long.parseLong(matcher.group(1)) > 0 && Long.parseLong(matcher.group(2)) > 0;
        } catch (NumberFormatException exception) {
            return false;
        }
    }
}
