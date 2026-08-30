package com.ssams.schedule.web.admin;

import com.ssams.global.i18n.LocalizedMessages;
import com.ssams.global.web.SensitiveResponseHeaders;
import com.ssams.schedule.application.AdminScheduleCalendarService;
import com.ssams.schedule.application.AdminScheduleCalendarService.CalendarMonth;
import com.ssams.schedule.application.RecurringLessonOccurrenceService;
import com.ssams.schedule.application.ScheduleNotFoundException;
import com.ssams.schedule.application.ScheduleValidationException;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.validation.BindingResult;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

import java.io.IOException;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.Locale;

@Controller
@RequestMapping("/admin/schedule")
public class AdminScheduleController {

    private static final String VIEW = "schedule/admin/calendar";

    private final AdminScheduleCalendarService calendarService;
    private final RecurringLessonOccurrenceService occurrenceService;
    private final LocalizedMessages messages;

    public AdminScheduleController(
            AdminScheduleCalendarService calendarService,
            RecurringLessonOccurrenceService occurrenceService,
            LocalizedMessages messages
    ) {
        this.calendarService = calendarService;
        this.occurrenceService = occurrenceService;
        this.messages = messages;
    }

    @GetMapping
    String calendar(
            @RequestParam(required = false)
            @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date,
            @RequestParam(required = false) Long lessonId,
            Model model,
            HttpServletResponse response
    ) {
        SensitiveResponseHeaders.preventCaching(response);
        CalendarMonth calendar = calendarService.findMonth(date);
        model.addAttribute("calendar", calendar);
        model.addAttribute("managedOccurrence", calendar.focusedLesson(lessonId));
        model.addAttribute("scheduleCalendarReturnTo", calendarReturnTo(calendar.focusDate()));
        return VIEW;
    }

    @PostMapping("/lessons/{lessonId}/occurrences/{lessonDate}/cancel")
    String cancelOccurrence(
            @PathVariable long lessonId,
            @PathVariable @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate lessonDate,
            @RequestParam(required = false)
            @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate returnDate,
            RedirectAttributes redirectAttributes,
            HttpServletResponse response,
            Locale locale
    ) {
        SensitiveResponseHeaders.preventCaching(response);
        try {
            occurrenceService.cancel(lessonId, lessonDate);
            addSuccess(
                    redirectAttributes,
                    "scheduleCalendar.occurrence.cancel.success",
                    locale
            );
        } catch (ScheduleValidationException exception) {
            addScheduleError(redirectAttributes, locale);
        }
        return occurrenceRedirect(returnDate, lessonId);
    }

    @PostMapping("/lessons/{lessonId}/occurrences/{lessonDate}/time")
    String changeOccurrenceTime(
            @PathVariable long lessonId,
            @PathVariable @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate lessonDate,
            @Valid @ModelAttribute("occurrenceTimeForm") OccurrenceTimeForm form,
            BindingResult bindingResult,
            @RequestParam(required = false)
            @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate returnDate,
            RedirectAttributes redirectAttributes,
            HttpServletResponse response,
            Locale locale
    ) {
        SensitiveResponseHeaders.preventCaching(response);
        if (bindingResult.hasErrors()) {
            addFormError(
                    redirectAttributes,
                    bindingResult,
                    "scheduleCalendar.occurrence.invalid",
                    locale
            );
            return occurrenceRedirect(returnDate, lessonId);
        }
        try {
            occurrenceService.changeTime(lessonId, lessonDate, form.getChangedStartTime());
            addSuccess(
                    redirectAttributes,
                    "scheduleCalendar.occurrence.time.success",
                    locale
            );
        } catch (ScheduleValidationException exception) {
            addScheduleError(redirectAttributes, locale);
        }
        return occurrenceRedirect(returnDate, lessonId);
    }

    @PostMapping("/lessons/{lessonId}/occurrences/{lessonDate}/restore")
    String restoreOccurrence(
            @PathVariable long lessonId,
            @PathVariable @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate lessonDate,
            @RequestParam(required = false)
            @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate returnDate,
            RedirectAttributes redirectAttributes,
            HttpServletResponse response,
            Locale locale
    ) {
        SensitiveResponseHeaders.preventCaching(response);
        try {
            occurrenceService.restore(lessonId, lessonDate);
            addSuccess(
                    redirectAttributes,
                    "scheduleCalendar.occurrence.restore.success",
                    locale
            );
        } catch (ScheduleValidationException exception) {
            addScheduleError(redirectAttributes, locale);
        }
        return occurrenceRedirect(returnDate, lessonId);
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

    private void addScheduleError(RedirectAttributes redirectAttributes, Locale locale) {
        redirectAttributes.addFlashAttribute(
                "scheduleError",
                messages.get("scheduleCalendar.occurrence.invalid", locale)
        );
    }

    private void addSuccess(
            RedirectAttributes redirectAttributes,
            String messageKey,
            Locale locale
    ) {
        redirectAttributes.addFlashAttribute(
                "scheduleSuccess",
                messages.get(messageKey, locale)
        );
    }

    private void addFormError(
            RedirectAttributes redirectAttributes,
            BindingResult bindingResult,
            String fallbackKey,
            Locale locale
    ) {
        String error = bindingResult.getAllErrors().stream()
                .map(message -> messages.get(message, locale))
                .filter(message -> message != null && !message.isBlank())
                .findFirst()
                .orElseGet(() -> messages.get(fallbackKey, locale));
        redirectAttributes.addFlashAttribute("scheduleError", error);
    }

    private static String calendarReturnTo(LocalDate date) {
        return "/admin/schedule?date=" + date;
    }

    private static String calendarRedirect(LocalDate returnDate) {
        if (returnDate == null || returnDate.getYear() < 1000 || returnDate.getYear() > 9999) {
            return "redirect:/admin/schedule";
        }
        return "redirect:" + calendarReturnTo(returnDate);
    }

    private static String occurrenceRedirect(LocalDate returnDate, long lessonId) {
        String redirect = calendarRedirect(returnDate);
        if (lessonId <= 0 || returnDate == null
                || returnDate.getYear() < 1000 || returnDate.getYear() > 9999) {
            return redirect;
        }
        return redirect + "&lessonId=" + lessonId + "#lesson-occurrence";
    }

    public static final class OccurrenceTimeForm {

        @NotNull(message = "{validation.scheduleOccurrence.time.required}")
        @DateTimeFormat(iso = DateTimeFormat.ISO.TIME)
        private LocalTime changedStartTime;

        public LocalTime getChangedStartTime() {
            return changedStartTime;
        }

        public void setChangedStartTime(LocalTime changedStartTime) {
            this.changedStartTime = changedStartTime;
        }
    }

}
