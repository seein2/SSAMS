package com.ssams.schedule.web.admin;

import com.ssams.account.application.AccountLanguagePreferenceService;
import com.ssams.auth.config.SecurityConfig;
import com.ssams.auth.web.RoleBasedAuthenticationSuccessHandler;
import com.ssams.auth.web.SafeAccessDeniedHandler;
import com.ssams.auth.web.SafeAuthenticationEntryPoint;
import com.ssams.auth.web.SafeAuthenticationFailureHandler;
import com.ssams.global.i18n.LanguageSession;
import com.ssams.global.i18n.LocalizedMessages;
import com.ssams.global.web.SafeHtmlNotFoundForwarder;
import com.ssams.schedule.application.AdminScheduleCalendarService;
import com.ssams.schedule.application.AdminScheduleCalendarService.CalendarDay;
import com.ssams.schedule.application.AdminScheduleCalendarService.CalendarEntry;
import com.ssams.schedule.application.AdminScheduleCalendarService.CalendarMonth;
import com.ssams.schedule.application.AdminScheduleCalendarService.CalendarWeek;
import com.ssams.schedule.application.AdminScheduleCalendarService.EntryKind;
import com.ssams.schedule.application.AdminScheduleCalendarService.EntryState;
import com.ssams.schedule.domain.FacilityClosure;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.HttpHeaders;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.YearMonth;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.stringContainsInOrder;
import static org.mockito.ArgumentMatchers.nullable;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.forwardedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.view;

@Import({
        SecurityConfig.class,
        RoleBasedAuthenticationSuccessHandler.class,
        SafeAccessDeniedHandler.class,
        SafeAuthenticationEntryPoint.class,
        SafeAuthenticationFailureHandler.class,
        SafeHtmlNotFoundForwarder.class,
        LocalizedMessages.class
})
@WebMvcTest(AdminScheduleController.class)
@DisplayName("관리자 통합 일정 웹 테스트")
class AdminScheduleWebIntegrationTest {

    private static final String PATH = "/admin/schedule";
    private static final LocalDate TODAY = LocalDate.of(2026, 9, 10);

    @Autowired
    MockMvc mockMvc;

    @MockitoBean
    UserDetailsService userDetailsService;

    @MockitoBean
    LanguageSession languageSession;

    @MockitoBean
    AccountLanguagePreferenceService accountLanguagePreferenceService;

    @MockitoBean
    AdminScheduleCalendarService calendarService;

    @BeforeEach
    void provideEmptyCalendarByDefault() {
        reset(calendarService);
        when(calendarService.findMonth(nullable(LocalDate.class)))
                .thenAnswer(invocation -> emptyMonth(
                        Optional.ofNullable(invocation.getArgument(0, LocalDate.class))
                                .orElse(TODAY)
                ));
    }

    @Test
    @DisplayName("통합 일정은 ADMIN만 조회할 수 있다")
    void scheduleCalendarIsAdminOnly() throws Exception {
        // given: 익명·COACH·ADMIN의 통합 일정 조회 요청

        // when: 각 역할로 같은 달력 URL을 조회
        // then: ADMIN 조회만 허용하고 인증·권한 오류는 안전한 화면으로 응답함
        mockMvc.perform(get(PATH))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/login"));
        mockMvc.perform(get(PATH).with(user("coach").roles("COACH")))
                .andExpect(status().isForbidden())
                .andExpect(forwardedUrl("/access-denied"));
        mockMvc.perform(get(PATH).with(admin()))
                .andExpect(status().isOk())
                .andExpect(view().name("schedule/admin/calendar"))
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, containsString("no-store")));
    }

    @Test
    @DisplayName("월간 달력은 수업·특별 일정·휴관 및 개별 변경 상태를 텍스트로 구분한다")
    void calendarRendersAllScheduleKindsAndStates() throws Exception {
        // given: 정상·시간변경·휴강·휴관제외 수업과 특별 일정, 공식·자체 휴관일
        LocalDate focusDate = LocalDate.of(2026, 9, 10);
        CalendarMonth calendar = populatedMonth(focusDate);
        when(calendarService.findMonth(focusDate)).thenReturn(calendar);

        // when: ADMIN이 2026년 9월 달력을 조회
        // then: 관리 링크와 오늘·필터, 모든 일정 종류 및 모바일 모달을 제공하되 빠른 추가와 빈 문구는 노출하지 않음
        mockMvc.perform(get(PATH)
                        .queryParam("date", focusDate.toString())
                        .locale(Locale.KOREAN)
                        .with(admin()))
                .andExpect(status().isOk())
                .andExpect(view().name("schedule/admin/calendar"))
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, containsString("no-store")))
                .andExpect(content().string(stringContainsInOrder(
                        "href=\"/css/admin-app.css\"",
                        "href=\"/css/schedule-calendar.css\"",
                        "href=\"/css/admin-schedule.css\""
                )))
                .andExpect(content().string(containsString(
                        "class=\"app-layout admin-app-page admin-schedule-page schedule-calendar-page\""
                )))
                .andExpect(content().string(containsString(
                        "class=\"card admin-calendar-card schedule-calendar-card\""
                )))
                .andExpect(content().string(containsString("수업 관리")))
                .andExpect(content().string(containsString(
                        "href=\"/admin/schedule/lessons\""
                )))
                .andExpect(content().string(not(containsString(
                        "href=\"/admin/schedule/lessons/new\""
                ))))
                .andExpect(content().string(containsString("특별 일정 관리")))
                .andExpect(content().string(containsString("휴관일 관리")))
                .andExpect(content().string(containsString(
                        "href=\"/admin/schedule/events\""
                )))
                .andExpect(content().string(containsString(
                        "href=\"/admin/schedule/closures?date=2026-09-10\""
                )))
                .andExpect(content().string(stringContainsInOrder(
                        "href=\"/admin/schedule?date=2026-08-01\"",
                        "id=\"calendar-month-heading\"",
                        "href=\"/admin/schedule?date=2026-10-01\""
                )))
                .andExpect(content().string(containsString(
                        "admin-calendar-month-navigation schedule-calendar-month-navigation"
                )))
                .andExpect(content().string(containsString(
                        "admin-calendar-month-button schedule-calendar-month-button"
                )))
                .andExpect(content().string(stringContainsInOrder(
                        "class=\"admin-calendar-filter\"",
                        "class=\"admin-calendar-focus-date\"",
                        "href=\"/admin/schedule?date=2026-09-10\""
                )))
                .andExpect(content().string(containsString(
                        "href=\"/admin/schedule?date=2026-09-10\""
                )))
                .andExpect(content().string(containsString("data-calendar-filter=\"ALL\"")))
                .andExpect(content().string(containsString(
                        "data-calendar-day-url=\"/admin/schedule?date=2026-09-10\""
                )))
                .andExpect(content().string(containsString(
                        "admin-calendar-grid schedule-calendar-grid"
                )))
                .andExpect(content().string(containsString(
                        "admin-calendar-weekdays schedule-calendar-weekdays"
                )))
                .andExpect(content().string(containsString(
                        "admin-calendar-week schedule-calendar-week"
                )))
                .andExpect(content().string(containsString(
                        "admin-calendar-day schedule-calendar-day"
                )))
                .andExpect(content().string(containsString(
                        "admin-calendar-day-header schedule-calendar-day-header"
                )))
                .andExpect(content().string(containsString(
                        "class=\"admin-calendar-day-number schedule-calendar-day-number\""
                )))
                .andExpect(content().string(containsString(
                        "data-calendar-closure-manage-url=\"/admin/schedule/closures?date=2026-09-10\""
                )))
                .andExpect(content().string(containsString("class=\"admin-calendar-mobile-preview\"")))
                .andExpect(content().string(containsString("data-calendar-preview-kind=\"LESSON\"")))
                .andExpect(content().string(containsString("data-calendar-preview-kind=\"EVENT\"")))
                .andExpect(content().string(containsString("data-calendar-preview-kind=\"CLOSURE\"")))
                .andExpect(content().string(containsString("data-calendar-preview-overflow")))
                .andExpect(content().string(containsString("data-calendar-day-dialog")))
                .andExpect(content().string(containsString("aria-labelledby=\"calendar-dialog-title\"")))
                .andExpect(content().string(containsString("data-calendar-dialog-close")))
                .andExpect(content().string(containsString("class=\"admin-calendar-mobile-fallback\"")))
                .andExpect(content().string(containsString("aria-label=\"2026년 9월 10일 목요일 일정 목록\"")))
                .andExpect(content().string(containsString("시간 변경")))
                .andExpect(content().string(containsString("휴강")))
                .andExpect(content().string(containsString("휴관 제외")))
                .andExpect(content().string(containsString("구청장배 수영 대회")))
                .andExpect(content().string(containsString(
                        "href=\"/admin/schedule/events/81\""
                )))
                .andExpect(content().string(containsString(
                        "href=\"/admin/schedule/lessons/14?date=2026-09-10#lesson-occurrence\""
                )))
                .andExpect(content().string(containsString("추석")))
                .andExpect(content().string(containsString("공휴일")))
                .andExpect(content().string(containsString(
                        "href=\"/admin/schedule/closures?date=2026-09-10#closure-91\""
                )))
                .andExpect(content().string(containsString("시설 보수")))
                .andExpect(content().string(containsString(
                        "href=\"/admin/schedule/closures?date=2026-09-11#closure-92\""
                )))
                .andExpect(content().string(not(containsString("자체 휴관"))))
                .andExpect(content().string(not(containsString("대한민국 공휴일 동기화"))))
                .andExpect(content().string(not(containsString("/holidays/sync"))))
                .andExpect(content().string(not(containsString("admin-calendar-legend"))))
                .andExpect(content().string(not(containsString("일요일 자체는 휴관일이 아니며"))))
                .andExpect(content().string(not(containsString("name=\"closureDate\""))))
                .andExpect(content().string(not(containsString("id=\"lesson-occurrence\""))))
                .andExpect(content().string(not(containsString("/occurrences/"))))
                .andExpect(content().string(not(containsString("data-calendar-entry-count"))))
                .andExpect(content().string(not(containsString("data-calendar-mobile-agenda"))))
                .andExpect(content().string(not(containsString("href=\"/admin/schedule/events/new"))))
                .andExpect(content().string(not(containsString("data-calendar-event-create"))))
                .andExpect(content().string(not(containsString("특별 일정 추가"))))
                .andExpect(content().string(not(containsString("등록된 항목 없음"))))
                .andExpect(content().string(not(containsString("data-calendar-empty-day"))))
                .andExpect(content().string(not(containsString("data-calendar-fallback-empty"))))
                .andExpect(content().string(not(containsString("admin-calendar-today-label"))))
                .andExpect(content().string(not(containsString("??scheduleCalendar.mobileAgendaLabel"))));
    }

    @Test
    @DisplayName("날짜가 없으면 집계 서비스의 KST 오늘을 선택 날짜와 오늘 링크로 사용한다")
    void missingDateUsesBusinessTodayForSelectionAndTodayLink() throws Exception {
        // given: KST 오늘이 2026년 9월 10일인 빈 달력 집계 결과

        // when: ADMIN이 date 쿼리 없이 통합 일정에 접근
        // then: 집계 서비스에 null을 전달하고 KST 오늘을 선택 날짜와 오늘 이동 링크에 표시함
        mockMvc.perform(get(PATH).with(admin()))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString(
                        "href=\"/admin/schedule?date=2026-09-10\""
                )))
                .andExpect(content().string(containsString("2026-09-10")))
                .andExpect(content().string(not(containsString(
                        "href=\"/admin/schedule/events/new"
                ))));
        verify(calendarService).findMonth(null);
    }

    @Test
    @DisplayName("관리자 달력은 학부모 달력과 같은 격자와 모바일 날짜 표시 크기를 사용한다")
    void calendarStylesShareParentVisualContract() throws Exception {
        // given: 공통 달력 골격, 관리자 달력 상호작용, 관리 화면 규칙을 나눠 담은 CSS 리소스
        String css = new ClassPathResource("static/css/schedule-calendar.css")
                .getContentAsString(StandardCharsets.UTF_8);
        String adminCss = new ClassPathResource("static/css/admin-schedule.css")
                .getContentAsString(StandardCharsets.UTF_8);

        // when: 관리자 전용 모바일 규칙과 파일 끝의 공통 모바일·390px 계약을 구분해 확인
        int sharedMobileStart = css.lastIndexOf("@media (max-width: 767px)");
        String adminMobile = css.substring(
                css.indexOf("@media (max-width: 767px)"),
                sharedMobileStart
        );
        String sharedMobile = css.substring(sharedMobileStart);
        String narrow = css.substring(css.lastIndexOf("@media (max-width: 390px)"));

        // then: 공통 CSS가 달력 골격을 소유하고 관리자는 버튼 우선순위·미리보기 공간과 관리 화면만 보완함
        assertThat(css).contains(
                ".schedule-calendar-card {\n    width: min(100%, 1180px);",
                ".admin-app-page.admin-schedule-page .schedule-calendar-month-button {",
                ".schedule-calendar-grid {\n    min-width: 0;\n    overflow: hidden;",
                ".schedule-calendar-day {\n    min-width: 0;\n    min-height: 142px;",
                ".schedule-calendar-day-number {\n    width: 36px;\n"
                        + "    min-width: 36px;\n    height: 36px;\n    min-height: 36px;",
                ".schedule-calendar-day.is-focused .schedule-calendar-day-number",
                ".admin-calendar-day {\n    padding: 6px;",
                ".admin-calendar-day-link:focus-visible {\n    outline: 3px solid var(--focus-ring-color);\n"
                        + "    outline-offset: -3px;"
        );
        assertThat(adminMobile).contains(
                ".schedule-calendar-day.admin-calendar-day {\n        min-height: 88px;",
                ".admin-calendar-day-link {\n        width: 44px;\n"
                        + "        min-width: 44px;\n        min-height: 44px;"
        );
        assertThat(sharedMobile).contains(
                ".schedule-calendar-day {\n        min-height: 80px;",
                ".schedule-calendar-day-number {\n        width: 34px;\n"
                        + "        min-width: 34px;\n        height: 34px;\n        min-height: 34px;"
        );
        assertThat(narrow).contains(
                ".schedule-calendar-day {\n        min-height: 76px;",
                ".schedule-calendar-day.admin-calendar-day {\n        min-height: 84px;"
        );
        assertThat(adminCss).contains(
                ".admin-schedule-page .calendar-management-card {",
                ".admin-schedule-page .compact-schedule-facts {",
                ".admin-schedule-page .calendar-occurrence-actions {",
                ".admin-schedule-page .calendar-time-change-form {",
                ".admin-schedule-page .calendar-closure-create-form {",
                ".admin-schedule-page .calendar-closure-list {"
        );
        assertThat(css).doesNotContain(
                ".calendar-management-card {",
                ".compact-schedule-facts {",
                ".calendar-occurrence-actions {",
                ".calendar-time-change-form {",
                ".calendar-closure-create-form {",
                ".calendar-closure-list {"
        );
    }

    private static CalendarMonth emptyMonth(LocalDate focusDate) {
        return new CalendarMonth(
                focusDate,
                TODAY,
                YearMonth.from(focusDate),
                LocalDate.of(2026, 8, 1),
                LocalDate.of(2026, 10, 1),
                List.of(new CalendarWeek(List.of(calendarDay(
                        focusDate,
                        focusDate,
                        List.of()
                ))))
        );
    }

    private static CalendarMonth populatedMonth(LocalDate focusDate) {
        return new CalendarMonth(
                focusDate,
                TODAY,
                YearMonth.of(2026, 9),
                LocalDate.of(2026, 8, 1),
                LocalDate.of(2026, 10, 1),
                List.of(new CalendarWeek(List.of(
                        calendarDay(LocalDate.of(2026, 9, 7), focusDate, List.of(
                                new CalendarEntry(
                                        EntryKind.LESSON,
                                        EntryState.NORMAL,
                                        null,
                                        null,
                                        LocalDate.of(2026, 9, 7),
                                        LocalTime.of(17, 0),
                                        LocalTime.of(17, 0),
                                        11,
                                        false
                                )
                        )),
                        calendarDay(LocalDate.of(2026, 9, 8), focusDate, List.of(
                                new CalendarEntry(
                                        EntryKind.LESSON,
                                        EntryState.TIME_CHANGED,
                                        null,
                                        null,
                                        LocalDate.of(2026, 9, 8),
                                        LocalTime.of(18, 0),
                                        LocalTime.of(17, 0),
                                        12,
                                        false
                                )
                        )),
                        calendarDay(LocalDate.of(2026, 9, 9), focusDate, List.of(
                                new CalendarEntry(
                                        EntryKind.LESSON,
                                        EntryState.CANCELLED,
                                        null,
                                        null,
                                        LocalDate.of(2026, 9, 9),
                                        LocalTime.of(17, 0),
                                        LocalTime.of(17, 0),
                                        13,
                                        false
                                )
                        )),
                        calendarDay(focusDate, focusDate, List.of(
                                new CalendarEntry(
                                        EntryKind.CLOSURE,
                                        EntryState.NORMAL,
                                        FacilityClosure.Source.OFFICIAL,
                                        "추석",
                                        focusDate,
                                        null,
                                        null,
                                        91,
                                        false
                                ),
                                new CalendarEntry(
                                        EntryKind.LESSON,
                                        EntryState.NORMAL,
                                        null,
                                        null,
                                        focusDate,
                                        LocalTime.of(17, 0),
                                        LocalTime.of(17, 0),
                                        14,
                                        true
                                ),
                                new CalendarEntry(
                                        EntryKind.EVENT,
                                        EntryState.NORMAL,
                                        null,
                                        "구청장배 수영 대회",
                                        focusDate,
                                        LocalTime.of(19, 0),
                                        null,
                                        81,
                                        false
                                )
                        )),
                        calendarDay(LocalDate.of(2026, 9, 11), focusDate, List.of(
                                new CalendarEntry(
                                        EntryKind.CLOSURE,
                                        EntryState.NORMAL,
                                        FacilityClosure.Source.CUSTOM,
                                        "시설 보수",
                                        LocalDate.of(2026, 9, 11),
                                        null,
                                        null,
                                        92,
                                        false
                                )
                        ))
                )))
        );
    }

    private static CalendarDay calendarDay(
            LocalDate date,
            LocalDate focusDate,
            List<CalendarEntry> entries
    ) {
        return new CalendarDay(
                date,
                true,
                date.equals(TODAY),
                date.equals(focusDate),
                entries.stream().anyMatch(entry -> entry.kind() == EntryKind.CLOSURE),
                entries
        );
    }

    private static org.springframework.test.web.servlet.request.RequestPostProcessor admin() {
        return user("schedule-admin").roles("ADMIN");
    }
}
