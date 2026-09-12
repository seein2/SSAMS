package com.ssams.schedule.web.coach;

import com.ssams.account.application.AccountSettingsService;
import com.ssams.account.domain.UserRole;
import com.ssams.auth.security.SsamsPrincipal;
import com.ssams.global.web.SensitiveResponseHeaders;
import com.ssams.schedule.application.AdminScheduleCalendarService;
import com.ssams.schedule.application.AdminScheduleCalendarService.CalendarMonth;
import com.ssams.schedule.application.ScheduleValidationException;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

import java.io.IOException;
import java.time.LocalDate;

@Controller
public class CoachScheduleController {

    private final AdminScheduleCalendarService calendarService;
    private final AccountSettingsService settingsService;

    public CoachScheduleController(
            AdminScheduleCalendarService calendarService,
            AccountSettingsService settingsService
    ) {
        this.calendarService = calendarService;
        this.settingsService = settingsService;
    }

    @GetMapping("/coach/schedule")
    String calendar(
            @RequestParam(required = false)
            @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date,
            @AuthenticationPrincipal SsamsPrincipal principal,
            Model model,
            HttpServletResponse response
    ) {
        SensitiveResponseHeaders.preventCaching(response);
        if (principal == null) {
            throw new AccessDeniedException("Active staff account is required");
        }
        UserRole role = settingsService.findSettings(principal.getUserId()).role();
        if (role != UserRole.ADMIN && role != UserRole.COACH) {
            throw new AccessDeniedException("Active staff account is required");
        }
        CalendarMonth calendar = calendarService.findMonth(date);
        model.addAttribute("calendar", calendar);
        model.addAttribute("scheduleCalendarPath", "/coach/schedule");
        model.addAttribute("scheduleCalendarActiveNav", "coach-schedule");
        model.addAttribute("scheduleReadOnly", true);
        model.addAttribute("scheduleCalendarReturnTo", "/coach/schedule?date=" + calendar.focusDate());
        return "schedule/admin/calendar";
    }

    @ExceptionHandler({
            ScheduleValidationException.class,
            MethodArgumentTypeMismatchException.class
    })
    void badRequest(HttpServletResponse response) throws IOException {
        SensitiveResponseHeaders.preventCaching(response);
        response.sendError(HttpStatus.BAD_REQUEST.value());
    }
}
