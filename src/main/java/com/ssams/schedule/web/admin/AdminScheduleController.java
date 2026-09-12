package com.ssams.schedule.web.admin;

import com.ssams.global.web.SensitiveResponseHeaders;
import com.ssams.schedule.application.AdminScheduleCalendarService;
import com.ssams.schedule.application.AdminScheduleCalendarService.CalendarMonth;
import com.ssams.schedule.application.ScheduleNotFoundException;
import com.ssams.schedule.application.ScheduleValidationException;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

import java.io.IOException;
import java.time.LocalDate;

@Controller
@RequestMapping("/admin/schedule")
public class AdminScheduleController {

    private static final String VIEW = "schedule/admin/calendar";

    private final AdminScheduleCalendarService calendarService;

    public AdminScheduleController(AdminScheduleCalendarService calendarService) {
        this.calendarService = calendarService;
    }

    @GetMapping
    String calendar(
            @RequestParam(required = false)
            @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date,
            Model model,
            HttpServletResponse response
    ) {
        SensitiveResponseHeaders.preventCaching(response);
        CalendarMonth calendar = calendarService.findMonth(date);
        model.addAttribute("calendar", calendar);
        model.addAttribute("scheduleCalendarPath", "/admin/schedule");
        model.addAttribute("scheduleCalendarActiveNav", "lesson-management");
        model.addAttribute("scheduleReadOnly", false);
        model.addAttribute("scheduleCalendarReturnTo", calendarReturnTo(calendar.focusDate()));
        return VIEW;
    }

    @ExceptionHandler(ScheduleNotFoundException.class)
    String notFound(HttpServletResponse response) {
        SensitiveResponseHeaders.preventCaching(response);
        response.setStatus(HttpStatus.NOT_FOUND.value());
        return "error/404";
    }

    @ExceptionHandler({
            ScheduleValidationException.class,
            MethodArgumentTypeMismatchException.class
    })
    void badRequest(HttpServletResponse response) throws IOException {
        SensitiveResponseHeaders.preventCaching(response);
        response.sendError(HttpStatus.BAD_REQUEST.value());
    }

    private static String calendarReturnTo(LocalDate date) {
        return "/admin/schedule?date=" + date;
    }

}
