package com.ssams.global.i18n;

import org.springframework.context.MessageSource;
import org.springframework.context.MessageSourceResolvable;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

@Component
public class LocalizedMessages {

    private final MessageSource messageSource;

    public LocalizedMessages(MessageSource messageSource) {
        this.messageSource = messageSource;
    }

    public String get(String key, Locale locale, Object... arguments) {
        return get(
                key,
                SupportedLanguage.fromLocaleOrKorean(locale),
                arguments
        );
    }

    public String get(MessageSourceResolvable message, Locale locale) {
        return messageSource.getMessage(
                message,
                SupportedLanguage.fromLocaleOrKorean(locale).locale()
        );
    }

    public Map<String, String> forLanguage(
            SupportedLanguage language,
            String... keys
    ) {
        Map<String, String> messages = new LinkedHashMap<>();
        for (String key : keys) {
            messages.put(key, get(key, language));
        }
        return Map.copyOf(messages);
    }

    private String get(
            String key,
            SupportedLanguage language,
            Object... arguments
    ) {
        return messageSource.getMessage(
                key,
                arguments,
                language.locale()
        );
    }
}
