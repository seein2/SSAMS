package com.ssams.child.web.admin;

import com.ssams.global.i18n.LocalizedMessages;
import com.ssams.global.web.SensitiveResponseHeaders;
import com.ssams.schedule.application.RecurringLessonService;
import com.ssams.schedule.application.ScheduleNotFoundException;
import com.ssams.schedule.application.ScheduleValidationException;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Controller;
import org.springframework.validation.BindingResult;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

import java.util.Locale;

@Controller
@RequestMapping("/admin/children/{childId}")
public class AdminChildLessonController {

    private static final String ASSIGNMENT_FORM_ATTRIBUTE = "childLessonAssignmentForm";
    private static final String SUCCESS_ATTRIBUTE = "childLessonSuccess";
    private static final String ERROR_ATTRIBUTE = "childLessonError";

    private final RecurringLessonService lessonService;
    private final LocalizedMessages messages;

    public AdminChildLessonController(
            RecurringLessonService lessonService,
            LocalizedMessages messages
    ) {
        this.lessonService = lessonService;
        this.messages = messages;
    }

    @PostMapping("/lesson-participations")
    String assignLesson(
            @PathVariable long childId,
            @Valid @ModelAttribute(ASSIGNMENT_FORM_ATTRIBUTE)
            ChildLessonAssignmentForm form,
            BindingResult bindingResult,
            RedirectAttributes redirectAttributes,
            HttpServletResponse response,
            Locale locale
    ) {
        SensitiveResponseHeaders.preventCaching(response);
        if (bindingResult.hasErrors()) {
            preserveAssignmentErrors(form, bindingResult, redirectAttributes, locale);
            return lessonsRedirect(childId);
        }

        try {
            lessonService.enroll(form.getLessonId(), childId, form.getStartDate());
            redirectAttributes.addFlashAttribute(
                    SUCCESS_ATTRIBUTE,
                    messages.get("schedule.participation.add.success", locale)
            );
        } catch (ScheduleValidationException exception) {
            bindingResult.reject(
                    "childLesson.invalid",
                    validationMessage(exception, locale)
            );
            preserveAssignmentErrors(form, bindingResult, redirectAttributes, locale);
        }
        return lessonsRedirect(childId);
    }

    @PostMapping("/lessons/{lessonId}/participations/{participationId}/end")
    String endParticipation(
            @PathVariable long childId,
            @PathVariable long lessonId,
            @PathVariable long participationId,
            RedirectAttributes redirectAttributes,
            HttpServletResponse response,
            Locale locale
    ) {
        SensitiveResponseHeaders.preventCaching(response);
        try {
            lessonService.endParticipationForChild(
                    childId,
                    lessonId,
                    participationId
            );
            redirectAttributes.addFlashAttribute(
                    SUCCESS_ATTRIBUTE,
                    messages.get("schedule.participation.end.success", locale)
            );
        } catch (ScheduleValidationException exception) {
            redirectAttributes.addFlashAttribute(
                    ERROR_ATTRIBUTE,
                    validationMessage(exception, locale)
            );
        }
        return lessonsRedirect(childId);
    }

    @ExceptionHandler(ScheduleNotFoundException.class)
    String notFound(HttpServletResponse response) {
        SensitiveResponseHeaders.preventCaching(response);
        response.setStatus(HttpStatus.NOT_FOUND.value());
        return "error/404";
    }

    private void preserveAssignmentErrors(
            ChildLessonAssignmentForm form,
            BindingResult bindingResult,
            RedirectAttributes attributes,
            Locale locale
    ) {
        attributes.addFlashAttribute(ASSIGNMENT_FORM_ATTRIBUTE, form);
        attributes.addFlashAttribute(
                BindingResult.MODEL_KEY_PREFIX + ASSIGNMENT_FORM_ATTRIBUTE,
                bindingResult
        );
        attributes.addFlashAttribute(
                ERROR_ATTRIBUTE,
                firstErrorOrFallback(bindingResult, locale)
        );
    }

    private String validationMessage(ScheduleValidationException exception, Locale locale) {
        String key = switch (exception.getReason()) {
            case CHILD_NOT_ACTIVE -> "schedule.validation.childNotActive";
            case PARTICIPATION_OUTSIDE_RULE ->
                    "schedule.validation.participationOutsideRule";
            case PARTICIPATION_OVERLAP -> "schedule.validation.participationOverlap";
            case PARTICIPATION_ALREADY_ENDED ->
                    "schedule.validation.participationAlreadyEnded";
            case PARTICIPATION_NOT_STARTED ->
                    "schedule.validation.participationNotStarted";
            case ENDED_RULE -> "schedule.validation.endedRule";
            default -> "schedule.validation.invalid";
        };
        return messages.get(key, locale);
    }

    private String firstErrorOrFallback(BindingResult bindingResult, Locale locale) {
        return bindingResult.getAllErrors().stream()
                .map(error -> messages.get(error, locale))
                .filter(message -> message != null && !message.isBlank())
                .findFirst()
                .orElseGet(() -> messages.get("schedule.validation.invalid", locale));
    }

    private static String lessonsRedirect(long childId) {
        return "redirect:/admin/children/" + childId + "#lessons";
    }
}
