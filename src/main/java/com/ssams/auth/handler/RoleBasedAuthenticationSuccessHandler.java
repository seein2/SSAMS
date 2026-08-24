package com.ssams.auth.handler;

import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.security.core.Authentication;
import org.springframework.security.web.DefaultRedirectStrategy;
import org.springframework.security.web.RedirectStrategy;
import org.springframework.security.web.authentication.AuthenticationSuccessHandler;
import org.springframework.stereotype.Component;

import java.io.IOException;

@Component
public final class RoleBasedAuthenticationSuccessHandler implements AuthenticationSuccessHandler {

	private final RedirectStrategy redirectStrategy = new DefaultRedirectStrategy();

	@Override
	public void onAuthenticationSuccess(
		HttpServletRequest request,
		HttpServletResponse response,
		Authentication authentication
	) throws IOException, ServletException {
		redirectStrategy.sendRedirect(request, response, resolveTarget(authentication));
	}

	private String resolveTarget(Authentication authentication) {
		if (hasAuthority(authentication, "ROLE_ADMIN")) {
			return "/admin";
		}
		if (hasAuthority(authentication, "ROLE_COACH")) {
			return "/coach";
		}
		if (hasAuthority(authentication, "ROLE_PARENT")) {
			return "/parent";
		}
		return "/";
	}

	private boolean hasAuthority(Authentication authentication, String authority) {
		return authentication.getAuthorities().stream()
			.anyMatch(granted -> granted.getAuthority().equals(authority));
	}
}
