package com.ssams.schedule.web.attendance;

import com.ssams.global.i18n.LocalizedMessages;
import com.ssams.global.web.SensitiveResponseHeaders;
import com.ssams.schedule.application.AttendanceState;
import com.ssams.schedule.application.RecurringLessonAttendanceService;
import com.ssams.schedule.application.RecurringLessonAttendanceService.AttendanceRegister;
import com.ssams.schedule.application.ScheduleNotFoundException;
import com.ssams.schedule.application.ScheduleValidationException;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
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
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

import java.io.IOException;
import java.time.LocalDate;
import java.util.Locale;

@Controller
@RequestMapping("/attendance/lessons/{lessonId}/occurrences/{lessonDate}")
public class RecurringLessonAttendanceController {

    private static final String FORM_ATTRIBUTE = "attendanceForm";
    private static final String VIEW = "attendance/manage";

    private final RecurringLessonAttendanceService attendanceService;
    private final LocalizedMessages messages;

    public RecurringLessonAttendanceController(
            RecurringLessonAttendanceService attendanceService,
            LocalizedMessages messages
    ) {
        this.attendanceService = attendanceService;
        this.messages = messages;
    }

    @GetMapping
    String register(
            @PathVariable long lessonId,
            @PathVariable @DateTimeFormat(iso = DateTimeFormat.ISO.DATE)
            LocalDate lessonDate,
            Model model,
            HttpServletResponse response
    ) {
        SensitiveResponseHeaders.preventCaching(response);
        AttendanceRegister register = attendanceService.findRegister(lessonId, lessonDate);
        if (!model.containsAttribute(FORM_ATTRIBUTE)) {
            model.addAttribute(FORM_ATTRIBUTE, RecurringLessonAttendanceForm.from(register));
        }
        addPageModel(model, register);
        return VIEW;
    }

    @PostMapping
    String save(
            @PathVariable long lessonId,
            @PathVariable @DateTimeFormat(iso = DateTimeFormat.ISO.DATE)
            LocalDate lessonDate,
            @Valid @ModelAttribute(FORM_ATTRIBUTE) RecurringLessonAttendanceForm form,
            BindingResult bindingResult,
            Model model,
            RedirectAttributes redirectAttributes,
            HttpServletResponse response,
            Locale locale
    ) {
        SensitiveResponseHeaders.preventCaching(response);
        if (bindingResult.hasErrors()) {
            return renderLatestWithError(
                    lessonId,
                    lessonDate,
                    model,
                    response,
                    HttpStatus.BAD_REQUEST,
                    "attendance.save.invalid",
                    locale
            );
        }
        try {
            attendanceService.save(
                    lessonId,
                    lessonDate,
                    form.getExpectedRevision(),
                    form.toCommand()
            );
            redirectAttributes.addFlashAttribute(
                    "attendanceSuccess",
                    messages.get("attendance.save.success", locale)
            );
            return redirect(lessonId, lessonDate);
        } catch (ScheduleValidationException exception) {
            if (exception.getReason() == ScheduleValidationException.Reason.ATTENDANCE_STALE) {
                return renderLatestWithError(
                        lessonId,
                        lessonDate,
                        model,
                        response,
                        HttpStatus.CONFLICT,
                        "attendance.save.conflict",
                        locale
                );
            }
            if (exception.getReason()
                    == ScheduleValidationException.Reason.ATTENDANCE_ROSTER_MISMATCH
                    || exception.getReason()
                    == ScheduleValidationException.Reason.INVALID_ATTENDANCE) {
                return renderLatestWithError(
                        lessonId,
                        lessonDate,
                        model,
                        response,
                        HttpStatus.BAD_REQUEST,
                        "attendance.save.invalid",
                        locale
                );
            }
            throw exception;
        }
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

    private String renderLatestWithError(
            long lessonId,
            LocalDate lessonDate,
            Model model,
            HttpServletResponse response,
            HttpStatus status,
            String messageKey,
            Locale locale
    ) {
        AttendanceRegister register = attendanceService.findRegister(lessonId, lessonDate);
        model.addAttribute(FORM_ATTRIBUTE, RecurringLessonAttendanceForm.from(register));
        model.addAttribute("attendanceError", messages.get(messageKey, locale));
        addPageModel(model, register);
        response.setStatus(status.value());
        return VIEW;
    }

    private static void addPageModel(Model model, AttendanceRegister register) {
        model.addAttribute("attendanceRegister", register);
        model.addAttribute("attendanceCounts", AttendanceCounts.from(register));
        model.addAttribute(
                "attendanceReturnTo",
                registerPath(register.lessonId(), register.lessonDate())
        );
    }

    private static String redirect(long lessonId, LocalDate lessonDate) {
        return "redirect:" + registerPath(lessonId, lessonDate);
    }

    private static String registerPath(long lessonId, LocalDate lessonDate) {
        return "/attendance/lessons/" + lessonId + "/occurrences/" + lessonDate;
    }

    public record AttendanceCounts(long present, long absent, long unrecorded) {

        private static AttendanceCounts from(AttendanceRegister register) {
            long present = register.students().stream()
                    .filter(student -> student.state() == AttendanceState.PRESENT)
                    .count();
            long absent = register.students().stream()
                    .filter(student -> student.state() == AttendanceState.ABSENT)
                    .count();
            return new AttendanceCounts(
                    present,
                    absent,
                    register.students().size() - present - absent
            );
        }
    }
}
