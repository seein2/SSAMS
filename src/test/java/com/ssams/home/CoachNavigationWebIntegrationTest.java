package com.ssams.home;

import com.ssams.TestcontainersConfiguration;
import com.ssams.account.domain.AppUser;
import com.ssams.account.repository.AppUserRepository;
import com.ssams.auth.security.SsamsPrincipal;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.servlet.i18n.SessionLocaleResolver;

import java.util.Locale;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@Import(TestcontainersConfiguration.class)
@AutoConfigureMockMvc
@SpringBootTest
@Transactional
@DisplayName("강사 공통 네비게이션 통합 테스트")
class CoachNavigationWebIntegrationTest {

    @Autowired MockMvc mvc;
    @Autowired AppUserRepository users;

    @ParameterizedTest
    @CsvSource({
            "/coach, /coach",
            "/coach/schedule, /coach/schedule",
            "/records/main, /records/main",
            "/records/main/history, /records/main",
            "/records/interval, /records/main",
            "/records/interval/session, /records/main",
            "/coach/notices, /coach/notices",
            "/settings, ''",
            "/attendance, ''"
    })
    @DisplayName("강사의 각 화면은 네 메뉴와 해당 메뉴의 활성 상태를 유지한다")
    void eachCoachPageKeepsFourWorkingNavigationLinks(String path, String activePath) throws Exception {
        // given: 학생이나 담당 수업을 지정하지 않은 활성 강사 계정
        AppUser coach = users.saveAndFlush(AppUser.createCoach("navigation.coach", "unused-hash", "강사"));

        // when: 강사가 홈·일정·기록·공지·설정·출석 화면 중 하나를 조회
        var result = mvc.perform(get(path).with(user(SsamsPrincipal.from(coach))))
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, containsString("no-store")))
                .andReturn();

        // then: 동일한 네 메뉴로 각 목적지에 연결하고 현재 위치만 활성화하며 관리자 메뉴는 노출하지 않음
        String navigation = navigation(result.getResponse().getContentAsString());
        var links = Pattern.compile("<a\\b[^>]*href=\"([^\"]+)\"[^>]*>").matcher(navigation);
        assertThat(links.results().map(match -> match.group(1)).toList())
                .containsExactly("/coach", "/coach/schedule", "/records/main", "/coach/notices");
        assertThat(navigation).contains(">홈</span>", ">일정</span>", ">기록</span>", ">공지</span>")
                .doesNotContain("/admin", "/parent", "학생 관리", "기록 관리");
        var activeLinks = Pattern.compile("<a\\b[^>]*aria-current=\"page\"[^>]*>").matcher(navigation);
        if (activePath.isEmpty()) {
            assertThat(activeLinks.find()).isFalse();
        } else {
            assertThat(activeLinks.find()).isTrue();
            assertThat(activeLinks.group()).contains("href=\"" + activePath + "\"");
            assertThat(activeLinks.find()).isFalse();
        }
    }

    @Test
    @DisplayName("영어 설정의 강사는 영어 네 메뉴와 공통 출석 카드를 본다")
    void englishCoachHomeUsesTranslatedNavigationAndSharedAttendanceCard() throws Exception {
        // given: 영어로 화면을 사용하는 활성 강사
        AppUser coach = users.saveAndFlush(AppUser.createCoach("english.coach", "unused-hash", "Coach"));

        // when: 영어 세션으로 강사 홈을 조회
        var result = mvc.perform(get("/coach").with(user(SsamsPrincipal.from(coach)))
                        .sessionAttr(SessionLocaleResolver.LOCALE_SESSION_ATTRIBUTE_NAME, Locale.ENGLISH))
                .andExpect(status().isOk()).andReturn();

        // then: 네 메뉴가 번역되고 관리자와 공유하는 출석 카드·스타일·스크립트가 제공됨
        String html = result.getResponse().getContentAsString();
        assertThat(navigation(html)).contains(">Home</span>", ">Schedule</span>", ">Records</span>", ">Notices</span>");
        assertThat(html).contains("<h1>Home</h1>", "attendance-summary-header", "/css/admin-app.css",
                "/js/admin/admin-app-layout.js").doesNotContain("#{");
    }

    private static String navigation(String html) {
        var matcher = Pattern.compile("<nav\\b[^>]*class=\"app-navigation\"[^>]*>.*?</nav>", Pattern.DOTALL)
                .matcher(html);
        assertThat(matcher.find()).isTrue();
        return matcher.group();
    }
}
