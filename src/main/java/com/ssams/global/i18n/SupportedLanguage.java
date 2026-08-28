package com.ssams.global.i18n;

import java.util.Locale;

public enum SupportedLanguage {

    KOREAN("ko", Locale.KOREAN),
    ENGLISH("en", Locale.ENGLISH);

    private final String code;
    private final Locale locale;

    SupportedLanguage(String code, Locale locale) {
        this.code = code;
        this.locale = locale;
    }

    public String code() {
        return code;
    }

    public Locale locale() {
        return locale;
    }

    public static SupportedLanguage fromCodeOrKorean(String code) {
        if (ENGLISH.code.equals(code)) {
            return ENGLISH;
        }
        return KOREAN;
    }

    public static SupportedLanguage fromLocaleOrKorean(Locale locale) {
        if (locale != null && ENGLISH.code.equals(locale.getLanguage())) {
            return ENGLISH;
        }
        return KOREAN;
    }
}
