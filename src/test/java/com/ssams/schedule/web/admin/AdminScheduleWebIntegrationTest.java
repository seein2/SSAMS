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
import com.ssams.schedule.application.RecurringLessonOccurrenceService;
import com.ssams.schedule.domain.FacilityClosure;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.time.LocalDate;
import java.time.LocalTime;
import java.time.YearMonth;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.mockito.ArgumentMatchers.nullable;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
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

    @MockitoBean
    RecurringLessonOccurrenceService occurrenceService;

    @BeforeEach
    void provideEmptyCalendarByDefault() {
        reset(
                calendarService,
                occurrenceService
        );
        when(calendarService.findMonth(nullable(LocalDate.class)))
                .thenAnswer(invocation -> emptyMonth(
                        Optional.ofNullable(invocation.getArgument(0, LocalDate.class))
                                .orElse(TODAY)
                ));
    }

    @Test
    @DisplayName("통합 일정은 ADMIN만 조회하고 수업 회차 변경은 CSRF를 요구한다")
    void scheduleCalendarIsAdminOnlyAndMutationsRequireCsrf() throws Exception {
        // given: 익명·COACH·ADMIN 요청과 수업 회차 변경 엔드포인트

        // when: 각 역할로 달력을 조회하고 ADMIN이 CSRF 없이 변경을 요청
        // then: ADMIN 조회만 허용하고 회차 변경 요청은 서비스 실행 전에 거부함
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
        mockMvc.perform(post(PATH + "/lessons/3/occurrences/2026-09-10/cancel")
                        .with(admin()))
                .andExpect(status().isForbidden());
        mockMvc.perform(post(PATH + "/lessons/3/occurrences/2026-09-10/time")
                        .with(admin())
                        .param("changedStartTime", "18:00"))
                .andExpect(status().isForbidden());
        mockMvc.perform(post(PATH + "/lessons/3/occurrences/2026-09-10/restore")
                        .with(admin()))
                .andExpect(status().isForbidden());
        verify(occurrenceService, never()).cancel(3, TODAY);
        verify(occurrenceService, never()).changeTime(3, TODAY, LocalTime.of(18, 0));
        verify(occurrenceService, never()).restore(3, TODAY);
    }

    @Test
    @DisplayName("월간 달력은 수업·일정·휴관 및 개별 변경 상태를 텍스트로 구분한다")
    void calendarRendersAllScheduleKindsAndStates() throws Exception {
        // given: 정상·시간변경·휴강·휴관제외 수업과 일정, 공식·자체 휴관일
        LocalDate focusDate = LocalDate.of(2026, 9, 10);
        CalendarMonth calendar = populatedMonth(focusDate);
        when(calendarService.findMonth(focusDate)).thenReturn(calendar);

        // when: ADMIN이 휴관 제외 수업이 선택된 2026년 9월 달력을 조회
        // then: 모든 종류·상태, 필터, 등록 링크와 날짜 칸 이동 정보를 표시하고 안내 범례는 제거함
        assertThat(calendar.focusedLesson(14L).effectiveTime())
                .isEqualTo(LocalTime.of(17, 0));
        mockMvc.perform(get(PATH)
                        .queryParam("date", focusDate.toString())
                        .queryParam("lessonId", "14")
                        .locale(Locale.KOREAN)
                        .with(admin()))
                .andExpect(status().isOk())
                .andExpect(view().name("schedule/admin/calendar"))
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, containsString("no-store")))
                .andExpect(content().string(containsString("수업 등록")))
                .andExpect(content().string(containsString("일정 등록")))
                .andExpect(content().string(containsString("휴관일 등록")))
                .andExpect(content().string(containsString(
                        "href=\"/admin/schedule/events/new?date=2026-09-10\""
                )))
                .andExpect(content().string(containsString(
                        "href=\"/admin/schedule/closures?date=2026-09-10\""
                )))
                .andExpect(content().string(containsString("data-calendar-filter=\"ALL\"")))
                .andExpect(content().string(containsString(
                        "data-calendar-day-url=\"/admin/schedule?date=2026-09-10\""
                )))
                .andExpect(content().string(containsString("시간 변경")))
                .andExpect(content().string(containsString("휴강")))
                .andExpect(content().string(containsString("휴관 제외")))
                .andExpect(content().string(containsString("구청장배 수영 대회")))
                .andExpect(content().string(containsString(
                        "href=\"/admin/schedule/events/81\""
                )))
                .andExpect(content().string(containsString("추석")))
                .andExpect(content().string(containsString("공휴일")))
                .andExpect(content().string(containsString("시설 보수")))
                .andExpect(content().string(containsString("자체 휴관")))
                .andExpect(content().string(not(containsString("대한민국 공휴일 동기화"))))
                .andExpect(content().string(not(containsString("/holidays/sync"))))
                .andExpect(content().string(not(containsString("admin-calendar-legend"))))
                .andExpect(content().string(not(containsString("일요일 자체는 휴관일이 아니며"))))
                .andExpect(content().string(not(containsString("name=\"closureDate\""))))
                .andExpect(content().string(containsString("id=\"lesson-occurrence\"")))
                .andExpect(content().string(containsString("name=\"_csrf\"")));
    }

    @Test
    @DisplayName("날짜가 없으면 집계 서비스의 KST 오늘을 선택 날짜와 등록 날짜로 사용한다")
    void missingDateUsesBusinessTodayFromCalendarService() throws Exception {
        // given: KST 오늘이 2026년 9월 10일인 빈 달력 집계 결과

        // when: ADMIN이 date 쿼리 없이 통합 일정에 접근
        // then: 집계 서비스에 null을 전달하고 KST 오늘을 선택·일정 등록 날짜로 표시함
        mockMvc.perform(get(PATH).with(admin()))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString(
                        "href=\"/admin/schedule/events/new?date=2026-09-10\""
                )))
                .andExpect(content().string(containsString("2026-09-10")));
        verify(calendarService).findMonth(null);
    }

    @Test
    @DisplayName("수업 회차 변경은 실행 후 선택 날짜와 수업으로 PRG한다")
    void mutationsUsePostRedirectGetAndDispatchToApplicationServices() throws Exception {
        // given: 2026년 9월 10일 선택 상태의 수업 회차 변경 요청

        // when: ADMIN이 휴강·시간 변경·기본 수업 복원을 각각 제출
        // then: 회차 서비스를 호출하고 원래 선택 날짜와 수업으로 리다이렉트함
        mockMvc.perform(post(PATH + "/lessons/3/occurrences/2026-09-10/cancel")
                        .with(admin()).with(csrf())
                        .param("returnDate", TODAY.toString()))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl(
                        PATH + "?date=2026-09-10&lessonId=3#lesson-occurrence"
                ));
        mockMvc.perform(post(PATH + "/lessons/3/occurrences/2026-09-10/time")
                        .with(admin()).with(csrf())
                        .param("returnDate", TODAY.toString())
                        .param("changedStartTime", "18:15"))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl(
                        PATH + "?date=2026-09-10&lessonId=3#lesson-occurrence"
                ));
        mockMvc.perform(post(PATH + "/lessons/3/occurrences/2026-09-10/restore")
                        .with(admin()).with(csrf())
                        .param("returnDate", TODAY.toString()))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl(
                        PATH + "?date=2026-09-10&lessonId=3#lesson-occurrence"
                ));
        verify(occurrenceService).cancel(3, TODAY);
        verify(occurrenceService).changeTime(3, TODAY, LocalTime.of(18, 15));
        verify(occurrenceService).restore(3, TODAY);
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
