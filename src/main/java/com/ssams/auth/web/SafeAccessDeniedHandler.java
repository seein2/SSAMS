package com.ssams.auth.web;

import com.ssams.global.web.SafeHtmlNotFoundForwarder;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.web.access.AccessDeniedHandler;
import org.springframework.security.web.access.AccessDeniedHandlerImpl;
import org.springframework.stereotype.Component;

import java.io.IOException;

@Component
public final class SafeAccessDeniedHandler implements AccessDeniedHandler {

	private static final Logger log = LoggerFactory.getLogger(SafeAccessDeniedHandler.class);

	private final AccessDeniedHandler delegate;
	private final SafeHtmlNotFoundForwarder notFoundForwarder;

	public SafeAccessDeniedHandler(SafeHtmlNotFoundForwarder notFoundForwarder) {
		AccessDeniedHandlerImpl delegate = new AccessDeniedHandlerImpl();
		delegate.setErrorPage("/access-denied");
		this.delegate = delegate;
		this.notFoundForwarder = notFoundForwarder;
	}

	@Override
	public void handle(
		HttpServletRequest request,
		HttpServletResponse response,
		AccessDeniedException accessDeniedException
	) throws IOException, ServletException {
		if (notFoundForwarder.forwardIfUnmappedNavigation(request, response)) {
			return;
		}
		log.warn("security_event=access_denied area={}", resolveArea(request.getRequestURI()));
		delegate.handle(request, response, accessDeniedException);
	}

	private String resolveArea(String servletPath) {
		if (servletPath.startsWith("/admin")) {
			return "admin";
		}
		if (servletPath.startsWith("/coach")) {
			return "coach";
		}
		if (servletPath.startsWith("/parent")) {
			return "parent";
		}
		return "protected";
	}
}
