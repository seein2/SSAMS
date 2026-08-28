package com.ssams.global.i18n;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.springframework.context.NoSuchMessageException;
import org.springframework.context.support.ResourceBundleMessageSource;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Properties;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@DisplayName("한국어·영어 메시지 번들 통합 테스트")
class MessageBundleIntegrationTest {

    @Test
    @DisplayName("한국어 기본 번들과 영어 번들의 키 집합이 일치한다")
    void koreanAndEnglishBundlesHaveTheSameKeys() throws IOException {
        // given: 실제 서비스가 사용하는 한국어 기본 번들과 영어 번들
        Properties korean = loadProperties("messages.properties");
        Properties english = loadProperties("messages_en.properties");

        // when: 두 번들의 메시지 키 집합을 비교
        var koreanKeys = korean.stringPropertyNames();
        var englishKeys = english.stringPropertyNames();

        // then: 어느 한쪽에만 있는 키 없이 완전히 일치함
        assertThat(koreanKeys).isNotEmpty().containsExactlyInAnyOrderElementsOf(englishKeys);
        assertThat(englishKeys).containsExactlyInAnyOrderElementsOf(koreanKeys);
    }

    @Test
    @DisplayName("실제 메시지는 지역별로 해석되고 지원하지 않는 지역은 한국어 기본 번들을 사용한다")
    void realMessagesResolveAndUnsupportedLocaleUsesKoreanBaseBundle() {
        // given: 시스템 Locale 대체를 비활성화한 실제 messages 번들 해석기
        ResourceBundleMessageSource messageSource = messageSource();

        // when: 홈 설명 키를 한국어·영어·미지원 프랑스어 Locale로 해석
        String korean = messageSource.getMessage("home.lead", null, Locale.KOREAN);
        String english = messageSource.getMessage("home.lead", null, Locale.ENGLISH);
        String unsupported = messageSource.getMessage("home.lead", null, Locale.FRENCH);

        // then: 한·영 번역이 원문 키 노출 없이 해석되고 미지원 Locale은 한국어로 대체됨
        assertThat(korean).isEqualTo("수영 강습 운영과 학부모 소통을 위한 서비스입니다.");
        assertThat(english)
                .isEqualTo("Manage swim lessons and communicate with parents in one place.")
                .isNotEqualTo("home.lead");
        assertThat(unsupported).isEqualTo(korean);
    }

    @Test
    @DisplayName("존재하지 않는 메시지 키를 원문 그대로 반환하지 않는다")
    void missingMessageKeyIsNotRenderedAsRawText() {
        // given: 원문 키를 기본값으로 반환하지 않는 실제 messages 번들 해석기
        ResourceBundleMessageSource messageSource = messageSource();

        // when: 번들에 존재하지 않는 키를 해석
        ThrowingCallable lookup = () ->
                messageSource.getMessage("missing.raw.key", null, Locale.ENGLISH);

        // then: 원문 키를 화면 문구로 노출하지 않고 명시적으로 해석 실패함
        assertThatThrownBy(lookup).isInstanceOf(NoSuchMessageException.class);
    }

    private Properties loadProperties(String resourceName) throws IOException {
        InputStream stream = getClass().getClassLoader().getResourceAsStream(resourceName);
        assertThat(stream).as(resourceName + " must exist").isNotNull();
        try (stream; InputStreamReader reader = new InputStreamReader(
                stream,
                StandardCharsets.UTF_8
        )) {
            Properties properties = new Properties();
            properties.load(reader);
            return properties;
        }
    }

    private ResourceBundleMessageSource messageSource() {
        ResourceBundleMessageSource messageSource = new ResourceBundleMessageSource();
        messageSource.setBasename("messages");
        messageSource.setDefaultEncoding(StandardCharsets.UTF_8.name());
        messageSource.setFallbackToSystemLocale(false);
        return messageSource;
    }
}
