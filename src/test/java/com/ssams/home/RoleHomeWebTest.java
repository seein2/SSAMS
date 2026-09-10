package com.ssams.home;

import com.ssams.account.application.AccountLanguagePreferenceService;
import com.ssams.auth.config.SecurityConfig;
import com.ssams.auth.web.RoleBasedAuthenticationSuccessHandler;
import com.ssams.auth.web.SafeAccessDeniedHandler;
import com.ssams.auth.web.SafeAuthenticationEntryPoint;
import com.ssams.auth.web.SafeAuthenticationFailureHandler;
import com.ssams.global.i18n.LanguageSession;
import com.ssams.global.web.SafeHtmlNotFoundForwarder;
import com.ssams.schedule.application.AdminScheduleCalendarService;
import com.ssams.schedule.application.AdminScheduleCalendarService.CalendarDay;
import com.ssams.schedule.application.RecurringLessonAttendanceService;
import com.ssams.schedule.application.RecurringLessonAttendanceService.AttendanceDay;
import com.ssams.schedule.application.RecurringLessonAttendanceService.LessonSummary;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.time.LocalDate;
import java.time.LocalTime;
import java.util.List;
import java.util.Locale;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.stringContainsInOrder;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.view;

@Import({
        SecurityConfig.class,
        RoleBasedAuthenticationSuccessHandler.class,
        SafeAccessDeniedHandler.class,
        SafeAuthenticationEntryPoint.class,
        SafeAuthenticationFailureHandler.class,
        SafeHtmlNotFoundForwarder.class
})
@WebMvcTest(RoleHomeController.class)
@DisplayName("관리자·강사 오늘 출석 카드 웹 테스트")
class RoleHomeWebTest {

    private static final LocalDate TODAY = LocalDate.of(2026, 9, 2);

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
    RecurringLessonAttendanceService attendanceService;

    @BeforeEach
    void provideTodayModels() {
        when(calendarService.findToday()).thenReturn(new CalendarDay(
                TODAY,
                true,
                true,
                true,
                false,
                List.of()
        ));
        when(attendanceService.findToday()).thenReturn(attendanceDay());
    }

    @Test
    void adminHomeShowsCompactAttendanceSummaryAndRegisterLink() throws Exception {
        // given: 30명 중 출석 24명·결석 2명·미입력 4명인 오늘 수업

        // when: ADMIN이 관리자 홈을 조회
        mockMvc.perform(get("/admin")
                        .with(user("admin").roles("ADMIN"))
                        .locale(Locale.KOREAN))
                // then: 학생 명단 대신 세 상태 요약과 전용 출석부 링크를 no-store로 제공
                .andExpect(status().isOk())
                .andExpect(view().name("home/admin"))
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, containsString("no-store")))
                .andExpect(content().string(containsString("출석관리")))
                .andExpect(content().string(stringContainsInOrder("출석", "24", "결석", "2", "미입력", "4")))
                .andExpect(content().string(containsString(
                        "href=\"/attendance?date=2026-09-02\""
                )))
                .andExpect(content().string(containsString("이어서 입력")))
                .andExpect(content().string(containsString("href=\"/css/attendance.css\"")));
    }

    @Test
    void coachHomeUsesTheSameAttendanceSummary() throws Exception {
        // given: 관리자와 동일한 오늘 출석 요약을 조회할 수 있는 COACH

        // when: COACH가 강사 홈을 조회
        mockMvc.perform(get("/coach")
                        .with(user("coach").roles("COACH"))
                        .locale(Locale.KOREAN))
                // then: 같은 전용 출석부 링크와 반응형 관리자 자산을 no-store로 제공
                .andExpect(status().isOk())
                .andExpect(view().name("home/coach"))
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, containsString("no-store")))
                .andExpect(content().string(containsString("출석관리")))
                .andExpect(content().string(containsString(
                        "href=\"/attendance?date=2026-09-02\""
                )))
                .andExpect(content().string(containsString("href=\"/css/admin-app.css\"")))
                .andExpect(content().string(containsString("href=\"/css/attendance.css\"")));
    }

    @ParameterizedTest(name = "[{index}] {0} 홈의 출석부 링크")
    @ValueSource(strings = {"ADMIN", "COACH"})
    @DisplayName("오늘 출석 수업이 없어도 관리자·강사 홈에서 출석부를 열 수 있다")
    void homeOffersDateNavigationWhenTodayHasNoAttendanceLesson(String role) throws Exception {
        // given: 휴강·휴관 또는 비수업일이라 출석 가능한 정규수업이 없는 오늘
        when(attendanceService.findToday()).thenReturn(new AttendanceDay(TODAY, List.of()));

        // when: 관리자 또는 강사가 자신의 홈을 조회
        mockMvc.perform(get("/" + role.toLowerCase(Locale.ROOT))
                        .with(user("staff").roles(role))
                        .locale(Locale.KOREAN))
                // then: 오늘 수업이 없다는 안내와 출석부로 바로 이동하는 링크를 표시
                .andExpect(status().isOk())
                .andExpect(content().string(containsString(
                        "오늘 출석을 입력할 정규수업이 없습니다."
                )))
                .andExpect(content().string(containsString("출석부 열기")))
                .andExpect(content().string(containsString(
                        "href=\"/attendance?date=2026-09-02\""
                )));
    }

    private static AttendanceDay attendanceDay() {
        return new AttendanceDay(
                TODAY,
                List.of(new LessonSummary(
                        7L,
                        TODAY,
                        LocalTime.of(16, 0),
                        3L,
                        30,
                        24,
                        2,
                        4
                ))
        );
    }
}
