package com.ssams.schedule.web.admin;

import com.ssams.global.i18n.LocalizedMessages;
import com.ssams.global.web.SensitiveResponseHeaders;
import com.ssams.schedule.application.RecurringLessonService;
import com.ssams.schedule.application.RecurringLessonService.RecurringLessonDetail;
import com.ssams.schedule.application.ScheduleNotFoundException;
import com.ssams.schedule.application.ScheduleValidationException;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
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
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

import java.time.DayOfWeek;
import java.util.Arrays;
import java.util.Locale;

@Controller
@RequestMapping("/admin/schedule/lessons")
public class AdminRecurringLessonController {

    private static final String CREATE_FORM_ATTRIBUTE = "recurringLessonCreateForm";
    private static final String CHANGE_FORM_ATTRIBUTE = "recurringLessonChangeForm";
    private static final String START_FORM_ATTRIBUTE = "participationStartForm";
    private static final String END_ERROR_ID_ATTRIBUTE = "participationEndErrorId";
    private static final String END_DATE_ATTRIBUTE = "participationEndDate";

    private final RecurringLessonService lessonService;
    private final LocalizedMessages messages;

    public AdminRecurringLessonController(
            RecurringLessonService lessonService,
            LocalizedMessages messages
    ) {
        this.lessonService = lessonService;
        this.messages = messages;
    }

    @GetMapping
    String lessons(Model model, HttpServletResponse response) {
        SensitiveResponseHeaders.preventCaching(response);
        model.addAttribute("lessons", lessonService.findAll());
        return "schedule/admin/list";
    }

    @GetMapping("/new")
    String newLesson(Model model, HttpServletResponse response) {
        SensitiveResponseHeaders.preventCaching(response);
        if (!model.containsAttribute(CREATE_FORM_ATTRIBUTE)) {
            model.addAttribute(CREATE_FORM_ATTRIBUTE, new RecurringLessonCreateForm());
        }
        addWeekdays(model);
        return "schedule/admin/new";
    }

    @PostMapping
    String createLesson(
            @Valid @ModelAttribute(CREATE_FORM_ATTRIBUTE) RecurringLessonCreateForm form,
            BindingResult bindingResult,
            Model model,
            RedirectAttributes redirectAttributes,
            HttpServletResponse response,
            Locale locale
    ) {
        SensitiveResponseHeaders.preventCaching(response);
        if (bindingResult.hasErrors()) {
            addWeekdays(model);
            return "schedule/admin/new";
        }
        try {
            long lessonId = lessonService.create(form.toCommand());
            redirectAttributes.addFlashAttribute(
                    "scheduleSuccess",
                    messages.get("schedule.create.success", locale)
            );
            return detailRedirect(lessonId);
        } catch (ScheduleValidationException exception) {
            bindingResult.reject(
                    "schedule.invalid",
                    validationMessage(exception, locale)
            );
            addWeekdays(model);
            return "schedule/admin/new";
        }
    }

    @GetMapping("/{lessonId}")
    String lessonDetail(
            @PathVariable long lessonId,
            Model model,
            HttpServletResponse response
    ) {
        SensitiveResponseHeaders.preventCaching(response);
        addLessonDetailPageModel(lessonId, model);
        return "schedule/admin/detail";
    }

    @GetMapping("/{lessonId}/edit")
    String editLesson(
            @PathVariable long lessonId,
            Model model,
        HttpServletResponse response
    ) {
        SensitiveResponseHeaders.preventCaching(response);
        RecurringLessonDetail lesson = findManageableDetail(lessonId);
        if (!model.containsAttribute(CHANGE_FORM_ATTRIBUTE)) {
            RecurringLessonChangeForm form = new RecurringLessonChangeForm();
            form.setWeekdays(new java.util.LinkedHashSet<>(lesson.weekdays()));
            form.setStartTime(lesson.startTime());
            form.setEndDate(lesson.endDate());
            form.setEffectiveDate(lesson.defaultEffectiveDate());
            model.addAttribute(CHANGE_FORM_ATTRIBUTE, form);
        }
        model.addAttribute("lesson", lesson);
        addWeekdays(model);
        return "schedule/admin/edit";
    }

    @PostMapping("/{lessonId}")
    String changeLesson(
            @PathVariable long lessonId,
            @Valid @ModelAttribute(CHANGE_FORM_ATTRIBUTE) RecurringLessonChangeForm form,
            BindingResult bindingResult,
            Model model,
            RedirectAttributes redirectAttributes,
            HttpServletResponse response,
            Locale locale
    ) {
        SensitiveResponseHeaders.preventCaching(response);
        if (bindingResult.hasErrors()) {
            model.addAttribute("lesson", findManageableDetail(lessonId));
            addWeekdays(model);
            return "schedule/admin/edit";
        }
        try {
            long resultingLessonId = lessonService.changeRule(lessonId, form.toCommand());
            redirectAttributes.addFlashAttribute(
                    "scheduleSuccess",
                    messages.get("schedule.change.success", locale)
            );
            return detailRedirect(resultingLessonId);
        } catch (ScheduleValidationException exception) {
            bindingResult.reject(
                    "schedule.invalid",
                    validationMessage(exception, locale)
            );
            model.addAttribute("lesson", findManageableDetail(lessonId));
            addWeekdays(model);
            return "schedule/admin/edit";
        }
    }

    @PostMapping("/{lessonId}/participations")
    String enroll(
            @PathVariable long lessonId,
            @Valid @ModelAttribute(START_FORM_ATTRIBUTE) LessonParticipationStartForm form,
            BindingResult bindingResult,
            RedirectAttributes redirectAttributes,
            HttpServletResponse response,
            Locale locale
    ) {
        SensitiveResponseHeaders.preventCaching(response);
        if (bindingResult.hasErrors()) {
            preserveStartFormErrors(form, bindingResult, redirectAttributes, locale);
            return participationRedirect(lessonId);
        }
        try {
            lessonService.enroll(lessonId, form.getChildId(), form.getStartDate());
            redirectAttributes.addFlashAttribute(
                    "scheduleSuccess",
                    messages.get("schedule.participation.add.success", locale)
            );
        } catch (ScheduleValidationException exception) {
            bindingResult.reject(
                    "schedule.invalid",
                    validationMessage(exception, locale)
            );
            preserveStartFormErrors(form, bindingResult, redirectAttributes, locale);
        }
        return participationRedirect(lessonId);
    }

    @PostMapping("/{lessonId}/participations/{participationId}/end")
    String endParticipation(
            @PathVariable long lessonId,
            @PathVariable long participationId,
            @Valid @ModelAttribute LessonParticipationEndForm form,
            BindingResult bindingResult,
            RedirectAttributes redirectAttributes,
            HttpServletResponse response,
            Locale locale
    ) {
        SensitiveResponseHeaders.preventCaching(response);
        if (bindingResult.hasErrors()) {
            preserveEndFormError(
                    participationId,
                    form,
                    bindingResult,
                    redirectAttributes,
                    locale
            );
            return participationRedirect(lessonId);
        }
        try {
            lessonService.endParticipation(
                    lessonId,
                    participationId,
                    form.getLastLessonDate()
            );
            redirectAttributes.addFlashAttribute(
                    "scheduleSuccess",
                    messages.get("schedule.participation.end.success", locale)
            );
        } catch (ScheduleValidationException exception) {
            bindingResult.reject(
                    "schedule.invalid",
                    validationMessage(exception, locale)
            );
            preserveEndFormError(
                    participationId,
                    form,
                    bindingResult,
                    redirectAttributes,
                    locale
            );
        }
        return participationRedirect(lessonId);
    }

    @ExceptionHandler(ScheduleNotFoundException.class)
    String notFound(HttpServletResponse response) {
        SensitiveResponseHeaders.preventCaching(response);
        response.setStatus(HttpStatus.NOT_FOUND.value());
        return "error/404";
    }

    private void addLessonDetailPageModel(long lessonId, Model model) {
        RecurringLessonDetail lesson = lessonService.findDetail(lessonId);
        model.addAttribute("lesson", lesson);
        if (!model.containsAttribute(START_FORM_ATTRIBUTE)) {
            LessonParticipationStartForm form = new LessonParticipationStartForm();
            lesson.candidates().stream().findFirst()
                    .ifPresent(candidate -> form.setChildId(candidate.childId()));
            model.addAttribute(START_FORM_ATTRIBUTE, form);
        }
    }

    private static void addWeekdays(Model model) {
        model.addAttribute("allWeekdays", Arrays.asList(DayOfWeek.values()));
    }

    private String validationMessage(ScheduleValidationException exception, Locale locale) {
        String key = switch (exception.getReason()) {
            case CHILD_NOT_ACTIVE -> "schedule.validation.childNotActive";
            case PARTICIPATION_OUTSIDE_RULE -> "schedule.validation.participationOutsideRule";
            case PARTICIPATION_OVERLAP -> "schedule.validation.participationOverlap";
            case PARTICIPATION_ALREADY_ENDED -> "schedule.validation.participationAlreadyEnded";
            case ENDED_RULE -> "schedule.validation.endedRule";
            case INVALID_EFFECTIVE_DATE -> "schedule.validation.effectiveDate";
            case SUPERSEDED_RULE -> "schedule.validation.supersededRule";
            case TODAY_LESSON_ALREADY_STARTED -> "schedule.validation.todayAlreadyStarted";
            case PARTICIPATION_CONFLICTS_WITH_CHANGED_RULE ->
                    "schedule.validation.changeParticipationConflict";
            case OCCURRENCE_CONFLICTS_WITH_CHANGED_RULE ->
                    "schedule.validation.changeOccurrenceConflict";
            case INVALID_OCCURRENCE -> "scheduleCalendar.occurrence.invalid";
            default -> "schedule.validation.invalid";
        };
        if (exception.getReason()
                == ScheduleValidationException.Reason.OCCURRENCE_CONFLICTS_WITH_CHANGED_RULE
                && exception.getConflictDate() != null) {
            return messages.get(key, locale, exception.getConflictDate());
        }
        return messages.get(key, locale);
    }

    private void preserveStartFormErrors(
            LessonParticipationStartForm form,
            BindingResult bindingResult,
            RedirectAttributes attributes,
            Locale locale
    ) {
        attributes.addFlashAttribute(START_FORM_ATTRIBUTE, form);
        attributes.addFlashAttribute(
                BindingResult.MODEL_KEY_PREFIX + START_FORM_ATTRIBUTE,
                bindingResult
        );
        attributes.addFlashAttribute(
                "scheduleError",
                firstErrorOrFallback(bindingResult, locale)
        );
    }

    private RecurringLessonDetail findManageableDetail(long lessonId) {
        RecurringLessonDetail lesson = lessonService.findDetail(lessonId);
        if (!lesson.managementAllowed()) {
            throw new ScheduleNotFoundException();
        }
        return lesson;
    }

    private void preserveEndFormError(
            long participationId,
            LessonParticipationEndForm form,
            BindingResult bindingResult,
            RedirectAttributes attributes,
            Locale locale
    ) {
        attributes.addFlashAttribute(END_ERROR_ID_ATTRIBUTE, participationId);
        if (form.getLastLessonDate() != null) {
            attributes.addFlashAttribute(END_DATE_ATTRIBUTE, form.getLastLessonDate());
        }
        attributes.addFlashAttribute(
                "scheduleError",
                firstErrorOrFallback(bindingResult, locale)
        );
    }

    private String firstErrorOrFallback(BindingResult bindingResult, Locale locale) {
        return bindingResult.getAllErrors().stream()
                .map(error -> messages.get(error, locale))
                .filter(message -> message != null && !message.isBlank())
                .findFirst()
                .orElseGet(() -> messages.get("schedule.validation.invalid", locale));
    }

    private static String detailRedirect(long lessonId) {
        return "redirect:/admin/schedule/lessons/" + lessonId;
    }

    private static String participationRedirect(long lessonId) {
        return detailRedirect(lessonId) + "#participations";
    }
}
