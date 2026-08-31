package com.ssams.schedule.web.admin;

import com.ssams.global.i18n.LocalizedMessages;
import com.ssams.global.web.SensitiveResponseHeaders;
import com.ssams.schedule.application.AdminScheduleCalendarService;
import com.ssams.schedule.application.RecurringLessonOccurrenceService;
import com.ssams.schedule.application.RecurringLessonService;
import com.ssams.schedule.application.RecurringLessonService.RecurringLessonDetail;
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
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.Arrays;
import java.util.Locale;

@Controller
@RequestMapping("/admin/schedule/lessons")
public class AdminRecurringLessonController {

    private static final String CREATE_FORM_ATTRIBUTE = "recurringLessonCreateForm";
    private static final String CHANGE_FORM_ATTRIBUTE = "recurringLessonChangeForm";
    private static final String LESSON_END_FORM_ATTRIBUTE = "recurringLessonEndForm";
    private static final String START_FORM_ATTRIBUTE = "participationStartForm";
    private static final String END_ERROR_ID_ATTRIBUTE = "participationEndErrorId";
    private static final String END_DATE_ATTRIBUTE = "participationEndDate";

    private final RecurringLessonService lessonService;
    private final AdminScheduleCalendarService calendarService;
    private final RecurringLessonOccurrenceService occurrenceService;
    private final LocalizedMessages messages;

    public AdminRecurringLessonController(
            RecurringLessonService lessonService,
            AdminScheduleCalendarService calendarService,
            RecurringLessonOccurrenceService occurrenceService,
            LocalizedMessages messages
    ) {
        this.lessonService = lessonService;
        this.calendarService = calendarService;
        this.occurrenceService = occurrenceService;
        this.messages = messages;
    }

    @GetMapping
    String lessons(Model model, HttpServletResponse response) {
        SensitiveResponseHeaders.preventCaching(response);
        model.addAttribute("lessons", lessonService.findCurrentLessons());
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
            @RequestParam(required = false)
            @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date,
            Model model,
            HttpServletResponse response
    ) {
        SensitiveResponseHeaders.preventCaching(response);
        addLessonDetailPageModel(lessonId, model);
        model.addAttribute(
                "scheduleLessonLanguageReturnTo",
                lessonDetailReturnTo(lessonId, date)
        );
        model.addAttribute(
                "scheduleLessonReturnTo",
                date == null ? "/admin/schedule/lessons" : calendarReturnTo(date)
        );
        model.addAttribute("scheduleLessonReturnsToCalendar", date != null);
        if (date != null) {
            model.addAttribute(
                    "managedOccurrence",
                    calendarService.findMonth(date).focusedLesson(lessonId)
            );
        }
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
            RecurringLessonDetail lesson = findManageableDetail(lessonId);
            model.addAttribute("lesson", lesson);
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
            RecurringLessonDetail lesson = findManageableDetail(lessonId);
            model.addAttribute("lesson", lesson);
            addWeekdays(model);
            return "schedule/admin/edit";
        }
    }

    @GetMapping("/{lessonId}/end")
    String endLessonForm(
            @PathVariable long lessonId,
            Model model,
            HttpServletResponse response
    ) {
        SensitiveResponseHeaders.preventCaching(response);
        RecurringLessonDetail lesson = findManageableDetail(lessonId);
        if (!model.containsAttribute(LESSON_END_FORM_ATTRIBUTE)) {
            RecurringLessonEndForm form = new RecurringLessonEndForm();
            form.setLastOperationDate(
                    lesson.endDate() == null
                            ? lesson.defaultEffectiveDate()
                            : lesson.endDate()
            );
            model.addAttribute(LESSON_END_FORM_ATTRIBUTE, form);
        }
        model.addAttribute("lesson", lesson);
        return "schedule/admin/end";
    }

    @PostMapping("/{lessonId}/end")
    String endLesson(
            @PathVariable long lessonId,
            @Valid @ModelAttribute(LESSON_END_FORM_ATTRIBUTE) RecurringLessonEndForm form,
            BindingResult bindingResult,
            Model model,
            RedirectAttributes redirectAttributes,
            HttpServletResponse response,
            Locale locale
    ) {
        SensitiveResponseHeaders.preventCaching(response);
        RecurringLessonDetail lesson = findManageableDetail(lessonId);
        if (bindingResult.hasErrors()) {
            model.addAttribute("lesson", lesson);
            return "schedule/admin/end";
        }
        try {
            lessonService.endLesson(lessonId, form.getLastOperationDate());
            redirectAttributes.addFlashAttribute(
                    "scheduleSuccess",
                    messages.get("schedule.end.success", locale)
            );
            return detailRedirect(lessonId);
        } catch (ScheduleValidationException exception) {
            if (exception.getReason() == ScheduleValidationException.Reason.ENDED_RULE
                    || exception.getReason()
                    == ScheduleValidationException.Reason.SUPERSEDED_RULE) {
                throw new ScheduleNotFoundException();
            }
            String message = validationMessage(exception, locale);
            if (exception.getReason()
                    == ScheduleValidationException.Reason.INVALID_LESSON_END_DATE) {
                bindingResult.rejectValue(
                        "lastOperationDate",
                        "schedule.invalid",
                        message
                );
            } else {
                bindingResult.reject("schedule.invalid", message);
            }
            model.addAttribute("lesson", lesson);
            return "schedule/admin/end";
        }
    }

    @PostMapping("/{lessonId}/occurrences/{lessonDate}/cancel")
    String cancelOccurrence(
            @PathVariable long lessonId,
            @PathVariable @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate lessonDate,
            RedirectAttributes redirectAttributes,
            HttpServletResponse response,
            Locale locale
    ) {
        SensitiveResponseHeaders.preventCaching(response);
        try {
            occurrenceService.cancel(lessonId, lessonDate);
            addOccurrenceSuccess(
                    redirectAttributes,
                    "scheduleCalendar.occurrence.cancel.success",
                    locale
            );
        } catch (ScheduleValidationException exception) {
            addOccurrenceError(redirectAttributes, locale);
        }
        return occurrenceRedirect(lessonId, lessonDate);
    }

    @PostMapping("/{lessonId}/occurrences/{lessonDate}/time")
    String changeOccurrenceTime(
            @PathVariable long lessonId,
            @PathVariable @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate lessonDate,
            @Valid @ModelAttribute("occurrenceTimeForm") OccurrenceTimeForm form,
            BindingResult bindingResult,
            RedirectAttributes redirectAttributes,
            HttpServletResponse response,
            Locale locale
    ) {
        SensitiveResponseHeaders.preventCaching(response);
        if (bindingResult.hasErrors()) {
            redirectAttributes.addFlashAttribute(
                    "scheduleError",
                    firstErrorOrFallback(
                            bindingResult,
                            "scheduleCalendar.occurrence.invalid",
                            locale
                    )
            );
            return occurrenceRedirect(lessonId, lessonDate);
        }
        try {
            occurrenceService.changeTime(lessonId, lessonDate, form.getChangedStartTime());
            addOccurrenceSuccess(
                    redirectAttributes,
                    "scheduleCalendar.occurrence.time.success",
                    locale
            );
        } catch (ScheduleValidationException exception) {
            addOccurrenceError(redirectAttributes, locale);
        }
        return occurrenceRedirect(lessonId, lessonDate);
    }

    @PostMapping("/{lessonId}/occurrences/{lessonDate}/restore")
    String restoreOccurrence(
            @PathVariable long lessonId,
            @PathVariable @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate lessonDate,
            RedirectAttributes redirectAttributes,
            HttpServletResponse response,
            Locale locale
    ) {
        SensitiveResponseHeaders.preventCaching(response);
        try {
            occurrenceService.restore(lessonId, lessonDate);
            addOccurrenceSuccess(
                    redirectAttributes,
                    "scheduleCalendar.occurrence.restore.success",
                    locale
            );
        } catch (ScheduleValidationException exception) {
            addOccurrenceError(redirectAttributes, locale);
        }
        return occurrenceRedirect(lessonId, lessonDate);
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

    @PostMapping("/{lessonId}/participations/{participationId}/cancel")
    String cancelPlannedParticipation(
            @PathVariable long lessonId,
            @PathVariable long participationId,
            RedirectAttributes redirectAttributes,
            HttpServletResponse response,
            Locale locale
    ) {
        SensitiveResponseHeaders.preventCaching(response);
        try {
            lessonService.cancelPlannedParticipation(lessonId, participationId);
            redirectAttributes.addFlashAttribute(
                    "scheduleSuccess",
                    messages.get("schedule.participation.cancel.success", locale)
            );
        } catch (ScheduleValidationException exception) {
            redirectAttributes.addFlashAttribute(
                    "scheduleError",
                    validationMessage(exception, locale)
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

    @ExceptionHandler({
            ScheduleValidationException.class,
            MethodArgumentTypeMismatchException.class
    })
    void badRequest(HttpServletResponse response) throws IOException {
        SensitiveResponseHeaders.preventCaching(response);
        response.sendError(HttpStatus.BAD_REQUEST.value());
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
            case DUPLICATE_LESSON_SLOT -> "schedule.validation.duplicateSlot";
            case CHILD_NOT_ACTIVE -> "schedule.validation.childNotActive";
            case PARTICIPATION_OUTSIDE_RULE -> "schedule.validation.participationOutsideRule";
            case PARTICIPATION_OVERLAP -> "schedule.validation.participationOverlap";
            case PARTICIPATION_ALREADY_ENDED -> "schedule.validation.participationAlreadyEnded";
            case PARTICIPATION_NOT_PLANNED -> "schedule.validation.participationNotPlanned";
            case ENDED_RULE -> "schedule.validation.endedRule";
            case INVALID_EFFECTIVE_DATE -> "schedule.validation.effectiveDate";
            case SUPERSEDED_RULE -> "schedule.validation.supersededRule";
            case TODAY_LESSON_ALREADY_STARTED -> "schedule.validation.todayAlreadyStarted";
            case PARTICIPATION_CONFLICTS_WITH_CHANGED_RULE ->
                    "schedule.validation.changeParticipationConflict";
            case INVALID_LESSON_END_DATE -> "schedule.validation.lessonEndDate";
            case PARTICIPATION_CONFLICTS_WITH_LESSON_END ->
                    "schedule.validation.endParticipationConflict";
            case OCCURRENCE_CONFLICTS_WITH_LESSON_END ->
                    "schedule.validation.endOccurrenceConflict";
            case OCCURRENCE_CONFLICTS_WITH_CHANGED_RULE ->
                    "schedule.validation.changeOccurrenceConflict";
            case INVALID_OCCURRENCE -> "scheduleCalendar.occurrence.invalid";
            default -> "schedule.validation.invalid";
        };
        if ((exception.getReason()
                == ScheduleValidationException.Reason.OCCURRENCE_CONFLICTS_WITH_CHANGED_RULE
                || exception.getReason()
                == ScheduleValidationException.Reason.OCCURRENCE_CONFLICTS_WITH_LESSON_END)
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
        return firstErrorOrFallback(bindingResult, "schedule.validation.invalid", locale);
    }

    private String firstErrorOrFallback(
            BindingResult bindingResult,
            String fallbackKey,
            Locale locale
    ) {
        return bindingResult.getAllErrors().stream()
                .map(error -> messages.get(error, locale))
                .filter(message -> message != null && !message.isBlank())
                .findFirst()
                .orElseGet(() -> messages.get(fallbackKey, locale));
    }

    private void addOccurrenceSuccess(
            RedirectAttributes redirectAttributes,
            String messageKey,
            Locale locale
    ) {
        redirectAttributes.addFlashAttribute(
                "scheduleSuccess",
                messages.get(messageKey, locale)
        );
    }

    private void addOccurrenceError(RedirectAttributes redirectAttributes, Locale locale) {
        redirectAttributes.addFlashAttribute(
                "scheduleError",
                messages.get("scheduleCalendar.occurrence.invalid", locale)
        );
    }

    private static String detailRedirect(long lessonId) {
        return "redirect:/admin/schedule/lessons/" + lessonId;
    }

    private static String lessonDetailReturnTo(long lessonId, LocalDate date) {
        String path = "/admin/schedule/lessons/" + lessonId;
        return date == null ? path : path + "?date=" + date;
    }

    private static String calendarReturnTo(LocalDate date) {
        return date == null ? "/admin/schedule" : "/admin/schedule?date=" + date;
    }

    private static String occurrenceRedirect(long lessonId, LocalDate lessonDate) {
        if (lessonDate.getYear() < 1000 || lessonDate.getYear() > 9999) {
            return detailRedirect(lessonId);
        }
        return "redirect:" + lessonDetailReturnTo(lessonId, lessonDate)
                + "#lesson-occurrence";
    }

    private static String participationRedirect(long lessonId) {
        return detailRedirect(lessonId) + "#participations";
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
