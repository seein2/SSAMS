package com.ssams.auth.web;

import com.ssams.global.web.SafeHtmlNotFoundForwarder;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.security.web.authentication.LoginUrlAuthenticationEntryPoint;
import org.springframework.stereotype.Component;

import java.io.IOException;

@Component
public final class SafeAuthenticationEntryPoint implements AuthenticationEntryPoint {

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
        loginEntryPoint.commence(request, response, authenticationException);
    }
}
