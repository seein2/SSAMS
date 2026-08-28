package com.ssams.global.i18n;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.LocaleResolver;

import java.util.Optional;

@Component
public class LanguageSession {

    private static final String EXPLICIT_LANGUAGE_ATTRIBUTE =
            LanguageSession.class.getName() + ".EXPLICIT_LANGUAGE";

    private final LocaleResolver localeResolver;

    public LanguageSession(LocaleResolver localeResolver) {
        this.localeResolver = localeResolver;
    }

    public SupportedLanguage current(HttpServletRequest request) {
        return SupportedLanguage.fromLocaleOrKorean(localeResolver.resolveLocale(request));
    }

    public Optional<SupportedLanguage> explicitSelection(HttpServletRequest request) {
        HttpSession session = request.getSession(false);
        if (session == null) {
            return Optional.empty();
        }
        synchronized (session) {
            Object stored = session.getAttribute(EXPLICIT_LANGUAGE_ATTRIBUTE);
            if (stored instanceof String code
                    && (SupportedLanguage.KOREAN.code().equals(code)
                    || SupportedLanguage.ENGLISH.code().equals(code))) {
                return Optional.of(SupportedLanguage.fromCodeOrKorean(code));
            }
            if (stored != null) {
                session.removeAttribute(EXPLICIT_LANGUAGE_ATTRIBUTE);
            }
            return Optional.empty();
        }
    }

    public void selectExplicitly(
            HttpServletRequest request,
            HttpServletResponse response,
            SupportedLanguage language
    ) {
        localeResolver.setLocale(request, response, language.locale());
        HttpSession session = request.getSession(true);
        synchronized (session) {
            session.setAttribute(EXPLICIT_LANGUAGE_ATTRIBUTE, language.code());
        }
    }

    public void restorePersisted(
            HttpServletRequest request,
            HttpServletResponse response,
            SupportedLanguage language
    ) {
        localeResolver.setLocale(request, response, language.locale());
        clearExplicitSelection(request.getSession(false));
    }

    public void clearExplicitSelection(HttpSession session) {
        if (session != null) {
            synchronized (session) {
                session.removeAttribute(EXPLICIT_LANGUAGE_ATTRIBUTE);
            }
        }
    }
}
