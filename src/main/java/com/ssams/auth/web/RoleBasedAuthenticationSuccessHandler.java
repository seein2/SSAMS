package com.ssams.auth.web;

import com.ssams.account.application.AccountLanguagePreferenceService;
import com.ssams.auth.security.SsamsPrincipal;
import com.ssams.global.i18n.LanguageSession;
import com.ssams.global.i18n.SupportedLanguage;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.security.core.Authentication;
import org.springframework.security.web.DefaultRedirectStrategy;
import org.springframework.security.web.RedirectStrategy;
import org.springframework.security.web.authentication.AuthenticationSuccessHandler;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.util.Optional;

@Component
public final class RoleBasedAuthenticationSuccessHandler implements AuthenticationSuccessHandler {

	private final RedirectStrategy redirectStrategy = new DefaultRedirectStrategy();
	private final LanguageSession languageSession;
	private final AccountLanguagePreferenceService preferenceService;

	public RoleBasedAuthenticationSuccessHandler(
		LanguageSession languageSession,
		AccountLanguagePreferenceService preferenceService
	) {
		this.languageSession = languageSession;
		this.preferenceService = preferenceService;
	}

	@Override
	public void onAuthenticationSuccess(
		HttpServletRequest request,
		HttpServletResponse response,
		Authentication authentication
	) throws IOException, ServletException {
		restoreOrPersistLanguage(request, response, authentication);
		String noticePath = SafeAuthenticationEntryPoint.consumeNoticeReturnPath(request);
		redirectStrategy.sendRedirect(request, response, resolveTarget(authentication, noticePath));
	}

	private void restoreOrPersistLanguage(
		HttpServletRequest request,
		HttpServletResponse response,
		Authentication authentication
	) {
		if (!(authentication.getPrincipal() instanceof SsamsPrincipal principal)) {
			return;
		}

		Optional<SupportedLanguage> explicitSelection =
			languageSession.explicitSelection(request);
		SupportedLanguage language = explicitSelection
			.orElseGet(() -> SupportedLanguage.fromCodeOrKorean(
				principal.getPreferredLang()
			));
		if (explicitSelection.isPresent()
			|| !language.code().equals(principal.getPreferredLang())) {
			preferenceService.changePreferredLanguage(principal.getUserId(), language);
		}
		languageSession.restorePersisted(request, response, language);
	}

	private String resolveTarget(Authentication authentication, String noticePath) {
		if (hasAuthority(authentication, "ROLE_ADMIN")) {
			return "/admin";
		}
		if (hasAuthority(authentication, "ROLE_COACH")) {
			return "/coach";
		}
		if (hasAuthority(authentication, "ROLE_PARENT")) {
			return noticePath != null ? noticePath : "/parent";
		}
		return "/";
	}

	private boolean hasAuthority(Authentication authentication, String authority) {
		return authentication.getAuthorities().stream()
			.anyMatch(granted -> granted.getAuthority().equals(authority));
	}
}
