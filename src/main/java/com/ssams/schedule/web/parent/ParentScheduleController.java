package com.ssams.schedule.web.parent;

import com.ssams.auth.security.SsamsPrincipal;
import com.ssams.child.application.ChildDashboardNotFoundException;
import com.ssams.child.application.UnavailableParentAccountException;
import com.ssams.global.web.SensitiveResponseHeaders;
import com.ssams.schedule.application.ParentScheduleCalendarService;
import com.ssams.schedule.application.ParentScheduleCalendarService.CalendarMonth;
import com.ssams.schedule.application.ScheduleValidationException;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

import java.io.IOException;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.time.format.ResolverStyle;
import java.util.Locale;
import java.util.regex.Pattern;

@Controller
public class ParentScheduleController {

    private static final Logger log = LoggerFactory.getLogger(ParentScheduleController.class);
    private static final String VIEW = "schedule/parent/calendar";
    private static final Pattern DATE_PARAMETER = Pattern.compile("\\d{4}-\\d{2}-\\d{2}");
    private static final DateTimeFormatter STRICT_DATE = DateTimeFormatter
            .ofPattern("uuuu-MM-dd", Locale.ROOT)
            .withResolverStyle(ResolverStyle.STRICT);

    private final ParentScheduleCalendarService calendarService;

    public ParentScheduleController(ParentScheduleCalendarService calendarService) {
        this.calendarService = calendarService;
    }

    @GetMapping("/parent/children/{childId}/schedule")
    String calendar(
            @PathVariable Long childId,
            @RequestParam(name = "date", required = false) String rawDate,
            @AuthenticationPrincipal SsamsPrincipal principal,
            Model model,
            HttpServletResponse response
    ) {
        SensitiveResponseHeaders.preventCaching(response);
        LocalDate requestedDate = parseDate(rawDate);
        try {
            CalendarMonth calendar = calendarService.findMonth(
                    principal.getUserId(),
                    childId,
                    requestedDate
            );
            String parentHomePath = "/parent/children/" + calendar.selectedChildId();
            String parentSchedulePath = parentHomePath
                    + "/schedule?date=" + calendar.focusDate();
            model.addAttribute("calendar", calendar);
            model.addAttribute("parentHomePath", parentHomePath);
            model.addAttribute("parentScheduleReturnTo", parentSchedulePath);
            model.addAttribute(
                    "parentScheduleSectionSuffix",
                    "/schedule?date=" + calendar.focusDate()
            );
        } catch (UnavailableParentAccountException exception) {
            throw new AccessDeniedException("Active parent account is required", exception);
        }
        return VIEW;
    }

    @ExceptionHandler(ChildDashboardNotFoundException.class)
    String childNotFound(HttpServletResponse response) {
        SensitiveResponseHeaders.preventCaching(response);
        response.setStatus(HttpStatus.NOT_FOUND.value());
        log.warn("security_event=parent_child_not_found");
        return "child/parent/not-found";
    }

    @ExceptionHandler({
            InvalidDateParameterException.class,
            ScheduleValidationException.class,
            MethodArgumentTypeMismatchException.class
    })
    void badRequest(HttpServletResponse response) throws IOException {
        SensitiveResponseHeaders.preventCaching(response);
        response.sendError(HttpStatus.BAD_REQUEST.value());
    }

    private static LocalDate parseDate(String rawDate) {
        if (rawDate == null) {
            return null;
        }
        if (!DATE_PARAMETER.matcher(rawDate).matches()) {
            throw new InvalidDateParameterException();
        }
        try {
            return LocalDate.parse(rawDate, STRICT_DATE);
        } catch (DateTimeParseException exception) {
            throw new InvalidDateParameterException();
        }
    }

    private static final class InvalidDateParameterException extends RuntimeException {
    }
}
