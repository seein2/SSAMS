package com.ssams.schedule.web.parent;

import com.ssams.account.application.AccountLanguagePreferenceService;
import com.ssams.account.domain.AppUser;
import com.ssams.auth.config.SecurityConfig;
import com.ssams.auth.security.SsamsPrincipal;
import com.ssams.auth.web.RoleBasedAuthenticationSuccessHandler;
import com.ssams.auth.web.SafeAccessDeniedHandler;
import com.ssams.auth.web.SafeAuthenticationEntryPoint;
import com.ssams.auth.web.SafeAuthenticationFailureHandler;
import com.ssams.child.application.ChildDashboardNotFoundException;
import com.ssams.child.application.MyChildSummary;
import com.ssams.child.application.UnavailableParentAccountException;
import com.ssams.child.domain.SwimLevel;
import com.ssams.global.i18n.LanguageSession;
import com.ssams.global.i18n.LocalizedMessages;
import com.ssams.global.web.SafeHtmlNotFoundForwarder;
import com.ssams.schedule.application.AttendanceState;
import com.ssams.schedule.application.ParentScheduleCalendarService;
import com.ssams.schedule.application.ParentScheduleCalendarService.CalendarDay;
import com.ssams.schedule.application.ParentScheduleCalendarService.CalendarEntry;
import com.ssams.schedule.application.ParentScheduleCalendarService.CalendarMonth;
import com.ssams.schedule.application.ParentScheduleCalendarService.CalendarWeek;
import com.ssams.schedule.application.ParentScheduleCalendarService.Closure;
import com.ssams.schedule.application.ParentScheduleCalendarService.EntryKind;
import com.ssams.schedule.application.ParentScheduleCalendarService.LessonLabel;
import com.ssams.schedule.application.ScheduleValidationException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.HttpHeaders;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.nio.charset.StandardCharsets;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.YearMonth;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

import static com.ssams.schedule.application.ScheduleValidationException.Reason.INVALID_RULE;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.stringContainsInOrder;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.ArgumentMatchers.nullable;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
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
@WebMvcTest(ParentScheduleController.class)
@DisplayName("학부모 일정 웹 테스트")
class ParentScheduleWebIntegrationTest {

    private static final long PARENT_ID = 31L;
    private static final long CHILD_ID = 42L;
    private static final LocalDate FOCUS_DATE = LocalDate.of(2026, 9, 10);
    private static final String PATH = "/parent/children/" + CHILD_ID + "/schedule";
    private static final Pattern CSRF_VALUE = Pattern.compile(
            "(?<=name=\"_csrf\" value=\")[^\"]+"
    );

    @Autowired
    MockMvc mockMvc;

    @MockitoBean
    UserDetailsService userDetailsService;

    @MockitoBean
    LanguageSession languageSession;

    @MockitoBean
    AccountLanguagePreferenceService accountLanguagePreferenceService;

    @MockitoBean
    ParentScheduleCalendarService calendarService;

    private SsamsPrincipal parentPrincipal;

    @BeforeEach
    void provideCalendarByDefault() {
        reset(calendarService);
        parentPrincipal = parentPrincipal(PARENT_ID);
        when(calendarService.findMonth(anyLong(), anyLong(), any()))
                .thenReturn(populatedCalendar());
        when(calendarService.findMonth(anyLong(), anyLong(), isNull()))
                .thenReturn(populatedCalendar());
    }

    @Test
    @DisplayName("학부모 일정은 PARENT만 조회할 수 있다")
    void scheduleIsParentOnly() throws Exception {
        // given: 익명·ADMIN·COACH 사용자의 학부모 일정 요청

        // when: 각 역할로 같은 자녀 일정 URL을 조회
        // then: 익명은 로그인으로 이동하고 ADMIN·COACH는 안전한 403으로 거부함
        mockMvc.perform(get(PATH))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/login"));
        mockMvc.perform(get(PATH).with(user("admin").roles("ADMIN")))
                .andExpect(status().isForbidden())
                .andExpect(forwardedUrl("/access-denied"));
        mockMvc.perform(get(PATH).with(user("coach").roles("COACH")))
                .andExpect(status().isForbidden())
                .andExpect(forwardedUrl("/access-denied"));
        verifyNoInteractions(calendarService);
    }

    @Test
    @DisplayName("날짜 누락은 Application의 KST 오늘 선택에 맡기고 결과 URL을 고정한다")
    void missingDateDelegatesDefaultingAndRendersCanonicalLinks() throws Exception {
        // given: KST 오늘이 선택된 학부모 월간 일정 결과

        // when: PARENT가 date 쿼리 없이 자녀 일정을 조회
        // then: null 날짜를 전달하고 오늘·월 이동·자녀 전환·언어 복귀 링크에 선택 날짜를 명시함
        mockMvc.perform(get(PATH)
                        .locale(Locale.KOREAN)
                        .with(user(parentPrincipal)))
                .andExpect(status().isOk())
                .andExpect(view().name("schedule/parent/calendar"))
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store, max-age=0"))
                .andExpect(content().string(stringContainsInOrder(
                        "href=\"/css/app.css\"",
                        "href=\"/css/schedule-calendar.css\"",
                        "href=\"/css/parent-schedule.css\""
                )))
                .andExpect(content().string(containsString(
                        "class=\"app-layout parent-schedule-page schedule-calendar-page\""
                )))
                .andExpect(content().string(containsString(
                        "class=\"card parent-schedule-card schedule-calendar-card\""
                )))
                .andExpect(content().string(containsString(
                        "parent-calendar-month-navigation schedule-calendar-month-navigation"
                )))
                .andExpect(content().string(containsString(
                        "parent-calendar-month-button schedule-calendar-month-button"
                )))
                .andExpect(content().string(containsString(
                        "parent-calendar-grid schedule-calendar-grid"
                )))
                .andExpect(content().string(containsString(
                        "parent-calendar-weekdays schedule-calendar-weekdays"
                )))
                .andExpect(content().string(containsString(
                        "parent-calendar-week schedule-calendar-week"
                )))
                .andExpect(content().string(containsString(
                        "parent-calendar-day schedule-calendar-day"
                )))
                .andExpect(content().string(containsString(
                        "parent-calendar-day-header schedule-calendar-day-header"
                )))
                .andExpect(content().string(containsString(
                        "href=\"/parent/children/42/schedule?date=2026-09-10\""
                )))
                .andExpect(content().string(containsString(
                        "name=\"returnTo\" value=\"/parent/children/42/schedule?date=2026-09-10\""
                )))
                .andExpect(content().string(containsString(
                        "href=\"/parent/children/43/schedule?date=2026-09-10\""
                )))
                .andExpect(content().string(containsString("aria-label=\"자녀 선택\"")))
                .andExpect(content().string(containsString(
                        "href=\"/parent/children/42/schedule?date=2026-08-01\""
                )))
                .andExpect(content().string(containsString(
                        "href=\"/parent/children/42/schedule?date=2026-10-01\""
                )))
                .andExpect(content().string(containsString("aria-current=\"page\"")))
                .andExpect(content().string(not(containsString("class=\"selector-label\""))));
        verify(calendarService).findMonth(PARENT_ID, CHILD_ID, null);
    }

    @ParameterizedTest(name = "[{index}] 잘못된 날짜 [{0}]")
    @ValueSource(strings = {
            "",
            " ",
            "2026-9-10",
            "2026-09-1",
            "2026-02-30",
            "not-a-date",
            "2026-09-10T17:00"
    })
    @DisplayName("빈 값과 엄격한 YYYY-MM-DD가 아닌 날짜는 400으로 거부한다")
    void invalidRawDateReturnsSafeBadRequest(String rawDate) throws Exception {
        // given: 누락이 아닌 빈 값·공백·오형식·존재하지 않는 날짜 문자열

        // when: PARENT가 해당 값을 date 쿼리로 전달
        // then: 조회 유스케이스를 실행하지 않고 no-store가 적용된 400을 반환함
        mockMvc.perform(get(PATH)
                        .queryParam("date", rawDate)
                        .with(user(parentPrincipal)))
                .andExpect(status().isBadRequest())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store, max-age=0"));
        verifyNoInteractions(calendarService);
    }

    @Test
    @DisplayName("지원하지 않는 업무 날짜는 no-store 400으로 반환한다")
    void unsupportedBusinessDateReturnsSafeBadRequest() throws Exception {
        // given: 형식은 맞지만 Application 지원 범위를 벗어나 검증 예외가 발생하는 날짜
        doThrow(new ScheduleValidationException(INVALID_RULE))
                .when(calendarService)
                .findMonth(PARENT_ID, CHILD_ID, LocalDate.of(999, 1, 1));

        // when: PARENT가 해당 날짜의 일정을 조회
        // then: 예외 세부사항 없이 no-store가 적용된 400을 반환함
        mockMvc.perform(get(PATH)
                        .queryParam("date", "0999-01-01")
                        .with(user(parentPrincipal)))
                .andExpect(status().isBadRequest())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store, max-age=0"));
    }

    @Test
    @DisplayName("날짜 셀 전체 링크와 조회 모달은 선택 날짜의 최소 정보만 안전하게 표시한다")
    void calendarRendersReadOnlyClosuresAndSortedEntries() throws Exception {
        // given: 공식·자체 휴관과 실제 시간이 반영된 수업, HTML 형태 제목의 일정

        // when: PARENT가 해당 날짜의 월간 일정을 조회
        // then: 셀 전체 링크와 모달에 휴관명·반복요일·실제 시간·출석 결과를 표시하고 민감한 관리 정보는 숨김
        mockMvc.perform(get(PATH)
                        .queryParam("date", FOCUS_DATE.toString())
                        .locale(Locale.KOREAN)
                        .with(user(parentPrincipal)))
                .andExpect(status().isOk())
                .andExpect(content().string(stringContainsInOrder(
                        "class=\"parent-calendar-day-link\"",
                        "href=\"/parent/children/42/schedule?date=2026-09-10#parent-schedule-agenda\"",
                        "parent-calendar-day-header",
                        "parent-calendar-closures",
                        "parent-calendar-entry-previews",
                        "parent-schedule-agenda",
                        "2026년 9월 10일 목요일",
                        "휴관",
                        "추석",
                        "휴관",
                        "시설 보수",
                        "수업",
                        "월",
                        "수",
                        "18:00",
                        "출석",
                        "일정",
                        "&lt;script&gt;대회&lt;/script&gt;",
                        "19:00"
                )))
                .andExpect(content().string(containsString("parent-calendar-grid")))
                .andExpect(content().string(containsString("/js/schedule/parent-calendar.js")))
                .andExpect(content().string(containsString(
                        "<dialog id=\"parent-schedule-dialog\" class=\"parent-calendar-day-dialog\""
                )))
                .andExpect(content().string(containsString("data-parent-calendar-day-dialog")))
                .andExpect(content().string(containsString("data-parent-calendar-dialog-content")))
                .andExpect(content().string(containsString("data-parent-calendar-dialog-close")))
                .andExpect(content().string(containsString(
                        "id=\"parent-schedule-agenda\" class=\"parent-schedule-agenda\""
                )))
                .andExpect(content().string(containsString(
                        "aria-labelledby=\"parent-schedule-agenda-heading\""
                )))
                .andExpect(content().string(not(containsString("<script>대회</script>"))))
                .andExpect(content().string(not(containsString("17:00"))))
                .andExpect(content().string(not(containsString("2026-09-01"))))
                .andExpect(content().string(not(containsString("계속"))))
                .andExpect(content().string(not(containsString("공휴일"))))
                .andExpect(content().string(not(containsString("자체 휴관"))))
                .andExpect(content().string(not(containsString("parent-schedule-entry-facts"))))
                .andExpect(content().string(not(containsString("/admin/"))))
                .andExpect(content().string(not(containsString("일정 수정"))))
                .andExpect(content().string(not(containsString("숨기기"))))
                .andExpect(content().string(not(containsString("resourceId"))))
                .andExpect(content().string(not(containsString("lessonId"))));
        verify(calendarService).findMonth(PARENT_ID, CHILD_ID, FOCUS_DATE);
    }

    @ParameterizedTest(name = "[{index}] 출석 상태 {0}")
    @EnumSource(AttendanceState.class)
    @DisplayName("학부모 수업 상세는 출석·결석 결과만 표시하고 미입력 및 개별 일정의 배지는 숨긴다")
    void attendanceBadgeOnlyRendersRecordedLessonState(AttendanceState attendanceState) throws Exception {
        // given: 각 출석 상태의 정규수업과 출석 대상이 아닌 개별 일정이 있는 날짜
        when(calendarService.findMonth(PARENT_ID, CHILD_ID, FOCUS_DATE))
                .thenReturn(populatedCalendar(attendanceState));

        // when: 학부모가 해당 날짜의 일정 상세를 조회
        String body = mockMvc.perform(get(PATH)
                        .queryParam("date", FOCUS_DATE.toString())
                        .locale(Locale.KOREAN)
                        .with(user(parentPrincipal)))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();

        // then: 입력된 수업만 결과 한 단어를 표시하고 미입력·공통 라벨·개별 일정의 배지는 없음
        assertThat(body).doesNotContain("출석 상태", "미입력");
        long badgeCount = Pattern.compile("class=\"parent-schedule-attendance(?:\\s[^\"]*)?\"")
                .matcher(body).results().count();
        if (attendanceState == AttendanceState.UNRECORDED) {
            assertThat(badgeCount).isZero();
        } else {
            String expectedLabel = attendanceState == AttendanceState.PRESENT ? "출석" : "결석";
            assertThat(badgeCount).isEqualTo(1);
            assertThat(body).containsPattern(
                    "<span class=\"parent-schedule-attendance\\s+is-"
                            + attendanceState.name().toLowerCase(Locale.ROOT)
                            + "\"[^>]*>\\s*<strong>" + expectedLabel + "</strong>\\s*</span>"
            );
        }
    }

    @Test
    @DisplayName("타인 자녀와 없는 자녀는 동일한 안전한 404를 반환한다")
    void foreignAndMissingChildrenHaveIdenticalNotFoundResponses() throws Exception {
        // given: 소유권 조회가 동일한 예외로 거부하는 타인 자녀와 미존재 자녀 ID
        reset(calendarService);
        doThrow(new ChildDashboardNotFoundException())
                .when(calendarService)
                .findMonth(anyLong(), anyLong(), nullable(LocalDate.class));

        // when: 같은 PARENT가 두 자녀 ID로 일정 화면을 요청
        MvcResult foreign = performNotFound(71L);
        MvcResult missing = performNotFound(Long.MAX_VALUE);

        // then: 무작위 CSRF 마스크를 제외한 본문과 주요 개인정보 보호 헤더가 모두 같음
        assertThat(normalizeCsrf(foreign.getResponse().getContentAsString()))
                .isEqualTo(normalizeCsrf(missing.getResponse().getContentAsString()))
                .doesNotContain("71", Long.toString(Long.MAX_VALUE), "childId", "소유권");
        assertThat(foreign.getResponse().getHeaderNames())
                .containsExactlyInAnyOrderElementsOf(missing.getResponse().getHeaderNames());
        assertThat(foreign.getResponse().getHeader(HttpHeaders.CACHE_CONTROL))
                .isEqualTo("no-store, max-age=0");
        assertThat(foreign.getResponse().getHeader("Referrer-Policy"))
                .isEqualTo(missing.getResponse().getHeader("Referrer-Policy"));
        assertThat(foreign.getResponse().getHeader("X-Robots-Tag"))
                .isEqualTo(missing.getResponse().getHeader("X-Robots-Tag"));
    }

    @Test
    @DisplayName("현재 DB에서 사용할 수 없는 PARENT 계정은 기존 세션으로 일정을 볼 수 없다")
    void unavailableParentIsForbidden() throws Exception {
        // given: 역할은 PARENT지만 Application이 현재 계정 상태를 사용할 수 없다고 판정한 세션
        doThrow(new UnavailableParentAccountException())
                .when(calendarService)
                .findMonth(PARENT_ID, CHILD_ID, FOCUS_DATE);

        // when: 기존 principal로 자녀 일정을 조회
        // then: 일정 결과를 노출하지 않고 안전한 접근 거부 화면을 반환함
        mockMvc.perform(get(PATH)
                        .queryParam("date", FOCUS_DATE.toString())
                        .with(user(parentPrincipal)))
                .andExpect(status().isForbidden())
                .andExpect(forwardedUrl("/access-denied"))
                .andExpect(content().string(not(containsString("<script>대회</script>"))));
        verify(calendarService).findMonth(PARENT_ID, CHILD_ID, FOCUS_DATE);
    }

    @Test
    @DisplayName("학부모 일정은 공통 달력 격자와 전용 모달·모바일 도구 모음을 조합한다")
    void mobileCalendarStylesKeepLayoutAndAccessibleTargets() throws Exception {
        // given: 관리자와 공유하는 달력 CSS 및 학부모 일정 전용 CSS 리소스
        String sharedCss = new ClassPathResource("static/css/schedule-calendar.css")
                .getContentAsString(StandardCharsets.UTF_8);
        String parentCss = new ClassPathResource("static/css/parent-schedule.css")
                .getContentAsString(StandardCharsets.UTF_8);

        // when: 공통 모바일 계약과 학부모 전용 모바일·390px 보정 규칙을 구분해 확인
        String sharedMobile = sharedCss.substring(
                sharedCss.lastIndexOf("@media (max-width: 767px)")
        );
        String sharedNarrow = sharedCss.substring(
                sharedCss.lastIndexOf("@media (max-width: 390px)")
        );
        String parentMobile = parentCss.substring(
                parentCss.indexOf("@media (max-width: 767px)")
        );
        String parentNarrow = parentCss.substring(
                parentCss.indexOf("@media (max-width: 390px)")
        );

        // then: 공통 CSS가 격자·최소 크기를 소유하고 학부모 CSS는 고정 높이·전체 셀 링크·모달을 보완함
        assertThat(sharedCss)
                .contains(
                        ".schedule-calendar-card {\n    width: min(100%, 1180px);",
                        ".schedule-calendar-grid {\n    min-width: 0;\n    overflow: hidden;",
                        "grid-template-columns: repeat(7, minmax(0, 1fr));",
                        ".schedule-calendar-day {\n    min-width: 0;\n    min-height: 142px;",
                        ".schedule-calendar-day-number {\n    width: 36px;\n"
                                + "    min-width: 36px;\n    height: 36px;\n    min-height: 36px;",
                        ".schedule-calendar-day.is-focused .schedule-calendar-day-number"
                );
        assertThat(parentCss)
                .contains(
                        ".parent-calendar-day-link {\n    min-width: 0;\n    height: 100%;",
                        ".parent-calendar-day-link:focus-visible",
                        "outline: 3px solid var(--focus-ring-color);",
                        ".parent-calendar-day-dialog {",
                        "overflow-x: hidden;",
                        "body.has-parent-calendar-dialog"
                )
                .doesNotContain(
                        ".selector-label",
                        ".parent-calendar-grid {",
                        ".parent-calendar-week {",
                        ".parent-calendar-day-number {"
                );
        assertThat(sharedMobile).contains(
                ".schedule-calendar-day {\n        min-height: 80px;",
                ".schedule-calendar-day-number {\n        width: 34px;\n"
                        + "        min-width: 34px;\n        height: 34px;\n        min-height: 34px;"
        );
        assertThat(sharedNarrow).contains(
                ".schedule-calendar-day {\n        min-height: 76px;"
        );
        assertThat(parentMobile).contains(
                ".parent-calendar-toolbar {\n        grid-template-columns: 1fr auto 1fr;",
                ".parent-calendar-month-navigation {\n        grid-column: 2;",
                ".parent-calendar-today-button {\n        grid-column: 3;\n"
                        + "        grid-row: 1;\n        justify-self: end;",
                ".parent-calendar-day {\n        height: 80px;\n        min-height: 80px;",
                ".parent-calendar-day-link {\n        height: 100%;"
        );
        assertThat(parentNarrow).contains(
                ".parent-calendar-day {\n        height: 76px;\n        min-height: 76px;",
                ".parent-schedule-shell {\n        min-width: 0;",
                ".parent-schedule-card {\n        min-width: 0;"
        );
    }

    private MvcResult performNotFound(long childId) throws Exception {
        return mockMvc.perform(get("/parent/children/{childId}/schedule", childId)
                        .with(user(parentPrincipal)))
                .andExpect(status().isNotFound())
                .andExpect(view().name("child/parent/not-found"))
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store, max-age=0"))
                .andExpect(header().string(HttpHeaders.PRAGMA, "no-cache"))
                .andExpect(header().string("Referrer-Policy", "no-referrer"))
                .andExpect(header().string("X-Robots-Tag", "noindex, nofollow, noarchive"))
                .andReturn();
    }

    private static CalendarMonth populatedCalendar() {
        return populatedCalendar(AttendanceState.PRESENT);
    }

    private static CalendarMonth populatedCalendar(AttendanceState attendanceState) {
        List<Closure> closures = List.of(
                new Closure("추석"),
                new Closure("시설 보수")
        );
        List<CalendarEntry> entries = List.of(
                new CalendarEntry(
                        EntryKind.REGULAR,
                        null,
                        new LessonLabel(List.of(DayOfWeek.MONDAY, DayOfWeek.WEDNESDAY)),
                        FOCUS_DATE,
                        LocalTime.of(18, 0),
                        attendanceState
                ),
                new CalendarEntry(
                        EntryKind.EVENT,
                        "<script>대회</script>",
                        null,
                        FOCUS_DATE,
                        LocalTime.of(19, 0),
                        null
                )
        );
        CalendarDay focusedDay = new CalendarDay(
                FOCUS_DATE,
                true,
                true,
                true,
                closures,
                entries
        );
        return new CalendarMonth(
                CHILD_ID,
                List.of(
                        new MyChildSummary(CHILD_ID, "가은", SwimLevel.BLUE),
                        new MyChildSummary(43L, "나은", SwimLevel.RED)
                ),
                FOCUS_DATE,
                FOCUS_DATE,
                YearMonth.of(2026, 9),
                LocalDate.of(2026, 8, 1),
                LocalDate.of(2026, 10, 1),
                List.of(new CalendarWeek(List.of(focusedDay)))
        );
    }

    private static SsamsPrincipal parentPrincipal(long parentId) {
        AppUser parent = AppUser.createInvitedParent("학부모", null, null);
        parent.completeInvitation("parent.schedule", "{noop}password");
        ReflectionTestUtils.setField(parent, "id", parentId);
        return SsamsPrincipal.from(parent);
    }

    private static String normalizeCsrf(String body) {
        return CSRF_VALUE.matcher(body).replaceAll("[CSRF]");
    }
}
