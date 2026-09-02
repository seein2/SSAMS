package com.ssams.home;

import com.ssams.schedule.application.AdminScheduleCalendarService;
import com.ssams.schedule.application.AdminScheduleCalendarService.CalendarDay;
import com.ssams.schedule.application.RecurringLessonAttendanceService;
import com.ssams.schedule.application.RecurringLessonAttendanceService.AttendanceDay;
import com.ssams.schedule.application.RecurringLessonAttendanceService.LessonSummary;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.ui.ExtendedModelMap;

import java.time.LocalDate;
import java.time.LocalTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class RoleHomeControllerTest {

    @Test
    void adminHomeProvidesTodaySchedule() {
        // given: 오늘 일정 조회 결과가 준비된 관리자 홈
        AdminScheduleCalendarService calendarService = mock(AdminScheduleCalendarService.class);
        CalendarDay today = new CalendarDay(
                LocalDate.of(2026, 9, 1),
                true,
                true,
                true,
                false,
                List.of()
        );
        RecurringLessonAttendanceService attendanceService = mock(
                RecurringLessonAttendanceService.class
        );
        AttendanceDay attendanceToday = attendanceDay();
        when(calendarService.findToday()).thenReturn(today);
        when(attendanceService.findToday()).thenReturn(attendanceToday);
        RoleHomeController controller = new RoleHomeController(
                calendarService,
                attendanceService
        );
        ExtendedModelMap model = new ExtendedModelMap();
        MockHttpServletResponse response = new MockHttpServletResponse();

        // when: 관리자 홈을 조회
        String view = controller.adminHome(model, response);

        // then: 오늘 일정과 출석 요약을 전달하고 민감한 응답의 캐시를 방지
        assertThat(view).isEqualTo("home/admin");
        assertThat(model.get("adminToday")).isSameAs(today);
        assertThat(model.get("attendanceToday")).isSameAs(attendanceToday);
        assertThat(response.getHeader(HttpHeaders.CACHE_CONTROL)).contains("no-store");
        verify(calendarService).findToday();
        verify(attendanceService).findToday();
    }

    @Test
    void coachHomeProvidesTodayAttendance() {
        // given: 오늘 출석 요약이 준비된 강사 홈
        AdminScheduleCalendarService calendarService = mock(
                AdminScheduleCalendarService.class
        );
        RecurringLessonAttendanceService attendanceService = mock(
                RecurringLessonAttendanceService.class
        );
        AttendanceDay attendanceToday = attendanceDay();
        when(attendanceService.findToday()).thenReturn(attendanceToday);
        RoleHomeController controller = new RoleHomeController(
                calendarService,
                attendanceService
        );
        ExtendedModelMap model = new ExtendedModelMap();
        MockHttpServletResponse response = new MockHttpServletResponse();

        // when: 강사 홈을 조회
        String view = controller.coachHome(model, response);

        // then: 출석 요약을 전달하고 관리자 일정 조회 없이 캐시를 방지
        assertThat(view).isEqualTo("home/coach");
        assertThat(model.get("attendanceToday")).isSameAs(attendanceToday);
        assertThat(response.getHeader(HttpHeaders.CACHE_CONTROL)).contains("no-store");
        verify(attendanceService).findToday();
    }

    private static AttendanceDay attendanceDay() {
        LocalDate date = LocalDate.of(2026, 9, 2);
        return new AttendanceDay(
                date,
                List.of(new LessonSummary(
                        3L,
                        date,
                        LocalTime.of(16, 0),
                        1L,
                        30,
                        24,
                        2,
                        4
                ))
        );
    }
}
