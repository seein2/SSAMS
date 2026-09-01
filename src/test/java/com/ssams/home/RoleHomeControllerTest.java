package com.ssams.home;

import com.ssams.schedule.application.AdminScheduleCalendarService;
import com.ssams.schedule.application.AdminScheduleCalendarService.CalendarDay;
import org.junit.jupiter.api.Test;
import org.springframework.ui.ExtendedModelMap;

import java.time.LocalDate;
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
        when(calendarService.findToday()).thenReturn(today);
        RoleHomeController controller = new RoleHomeController(calendarService);
        ExtendedModelMap model = new ExtendedModelMap();

        // when: 관리자 홈을 조회
        String view = controller.adminHome(model);

        // then: 관리자 홈 화면에 오늘 날짜와 일정 정보를 전달
        assertThat(view).isEqualTo("home/admin");
        assertThat(model.get("adminToday")).isSameAs(today);
        verify(calendarService).findToday();
    }
}
