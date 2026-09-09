package com.ssams.schedule.web.admin;

import com.ssams.child.application.ChildScheduleOption;
import com.ssams.child.domain.ChildStatus;
import com.ssams.global.i18n.LocalizedMessages;
import com.ssams.global.web.SensitiveResponseHeaders;
import com.ssams.schedule.application.FacilityClosureService;
import com.ssams.schedule.application.ScheduleEventService;
import com.ssams.schedule.application.ScheduleEventService.EventDetail;
import com.ssams.schedule.application.ScheduleNotFoundException;
import com.ssams.schedule.application.ScheduleValidationException;
import com.ssams.schedule.domain.ScheduleEvent;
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
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

import java.time.LocalDate;
import java.time.DateTimeException;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

@Controller
@RequestMapping("/admin/schedule/events")
public class AdminScheduleEventController {

    private static final String FORM_ATTRIBUTE = "scheduleEventForm";
    private static final String LIST_VIEW = "schedule/admin/events/list";
    private static final String CREATE_VIEW = "schedule/admin/events/new";
    private static final String DETAIL_VIEW = "schedule/admin/events/detail";
    private static final String EDIT_VIEW = "schedule/admin/events/edit";

    private final ScheduleEventService eventService;
    private final FacilityClosureService closureService;
    private final LocalizedMessages messages;

    public AdminScheduleEventController(
            ScheduleEventService eventService,
            FacilityClosureService closureService,
            LocalizedMessages messages
    ) {
        this.eventService = eventService;
        this.closureService = closureService;
        this.messages = messages;
    }

    @GetMapping
    String events(Model model, HttpServletResponse response) {
        SensitiveResponseHeaders.preventCaching(response);
        model.addAttribute("events", eventService.findAll());
        return LIST_VIEW;
    }

    @GetMapping("/new")
    String newEvent(
            @RequestParam(required = false)
            @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date,
            Model model,
            HttpServletResponse response
    ) {
        SensitiveResponseHeaders.preventCaching(response);
        if (!model.containsAttribute(FORM_ATTRIBUTE)) {
            ScheduleEventForm.Create form = ScheduleEventForm.Create.create(date);
            model.addAttribute(FORM_ATTRIBUTE, form);
        }
        addCreatePageModel(model);
        return CREATE_VIEW;
    }

    @PostMapping
    String createEvent(
            @Valid @ModelAttribute(FORM_ATTRIBUTE) ScheduleEventForm.Create form,
            BindingResult bindingResult,
            Model model,
            RedirectAttributes redirectAttributes,
            HttpServletResponse response,
            Locale locale
    ) {
        SensitiveResponseHeaders.preventCaching(response);
        if (!bindingResult.hasFieldErrors("eventDates")) {
            try {
                if (form.parseEventDates().size() > ScheduleEventService.MAX_EVENT_DATES) {
                    bindingResult.rejectValue("eventDates", "validation.scheduleEvent.eventDates.size");
                }
            } catch (IllegalArgumentException | DateTimeException exception) {
                bindingResult.rejectValue("eventDates", "validation.scheduleEvent.eventDates.invalid");
            }
        }
        if (bindingResult.hasErrors()) {
            addCreatePageModel(model);
            return CREATE_VIEW;
        }
        try {
            int createdCount = eventService.create(form.toCommand());
            redirectAttributes.addFlashAttribute(
                    "scheduleEventSuccess",
                    messages.get("scheduleEvent.create.success", locale, createdCount)
            );
            return "redirect:/admin/schedule/events";
        } catch (ScheduleValidationException exception) {
            rejectValidation(bindingResult, exception, locale);
            addCreatePageModel(model);
            return CREATE_VIEW;
        }
    }

    @GetMapping("/{eventId}")
    String eventDetail(
            @PathVariable long eventId,
            Model model,
            HttpServletResponse response
    ) {
        SensitiveResponseHeaders.preventCaching(response);
        model.addAttribute("event", eventService.findDetail(eventId));
        return DETAIL_VIEW;
    }

    @GetMapping("/{eventId}/edit")
    String editEvent(
            @PathVariable long eventId,
            Model model,
            HttpServletResponse response
    ) {
        SensitiveResponseHeaders.preventCaching(response);
        EventDetail event = findEditableDetail(eventId);
        if (!model.containsAttribute(FORM_ATTRIBUTE)) {
            model.addAttribute(FORM_ATTRIBUTE, formFrom(event));
        }
        addEditPageModel(model, event);
        return EDIT_VIEW;
    }

    @PostMapping("/{eventId}")
    String updateEvent(
            @PathVariable long eventId,
            @Valid @ModelAttribute(FORM_ATTRIBUTE) ScheduleEventForm.Edit form,
            BindingResult bindingResult,
            Model model,
            RedirectAttributes redirectAttributes,
            HttpServletResponse response,
            Locale locale
    ) {
        SensitiveResponseHeaders.preventCaching(response);
        EventDetail event = findEditableDetail(eventId);
        if (bindingResult.hasErrors()) {
            addEditPageModel(model, event);
            return EDIT_VIEW;
        }
        try {
            eventService.update(eventId, form.toCommand());
            redirectAttributes.addFlashAttribute(
                    "scheduleEventSuccess",
                    messages.get("scheduleEvent.edit.success", locale)
            );
            return detailRedirect(eventId);
        } catch (ScheduleValidationException exception) {
            if (exception.getReason()
                    == ScheduleValidationException.Reason.EVENT_ALREADY_STARTED) {
                redirectAttributes.addFlashAttribute(
                        "scheduleEventError",
                        validationMessage(exception, locale)
                );
                return detailRedirect(eventId);
            }
            rejectValidation(bindingResult, exception, locale);
            addEditPageModel(model, findEditableDetail(eventId));
            return EDIT_VIEW;
        }
    }

    @PostMapping("/{eventId}/hide")
    String hideEvent(
            @PathVariable long eventId,
            @RequestParam(defaultValue = "false") boolean returnToList,
            RedirectAttributes redirectAttributes,
            HttpServletResponse response,
            Locale locale
    ) {
        SensitiveResponseHeaders.preventCaching(response);
        LocalDate eventDate = eventService.hide(eventId);
        redirectAttributes.addFlashAttribute(
                returnToList ? "scheduleEventSuccess" : "scheduleSuccess",
                messages.get("scheduleEvent.detail.hide.success", locale)
        );
        if (returnToList) {
            return "redirect:/admin/schedule/events";
        }
        return calendarRedirect(eventDate);
    }

    @ExceptionHandler(ScheduleNotFoundException.class)
    String notFound(HttpServletResponse response) {
        SensitiveResponseHeaders.preventCaching(response);
        response.setStatus(HttpStatus.NOT_FOUND.value());
        return "error/404";
    }

    private void addCreatePageModel(Model model) {
        addEnumOptions(model);
        model.addAttribute("multipleEventDates", true);
        ScheduleEventForm.Create form = (ScheduleEventForm.Create) model.getAttribute(FORM_ATTRIBUTE);
        List<LocalDate> selectedDates;
        try {
            selectedDates = form.parseEventDates();
            if (selectedDates.size() > ScheduleEventService.MAX_EVENT_DATES) {
                selectedDates = List.of();
            }
        } catch (IllegalArgumentException | DateTimeException exception) {
            selectedDates = List.of();
        }
        model.addAttribute("selectedEventDates", selectedDates);
        model.addAttribute("scheduleEventCancelTo", selectedDates.isEmpty()
                ? "/admin/schedule" : "/admin/schedule?date=" + selectedDates.getFirst());
        Map<LocalDate, List<FacilityClosureService.ActiveClosure>> closuresByDate = new LinkedHashMap<>();
        for (LocalDate selectedDate : selectedDates) {
            List<FacilityClosureService.ActiveClosure> closures = closureService.findActiveOn(selectedDate);
            if (!closures.isEmpty()) {
                closuresByDate.put(selectedDate, closures);
            }
        }
        form.getClosureConfirmedDates().retainAll(closuresByDate.keySet());
        model.addAttribute("activeClosuresByDate", closuresByDate);
        List<ChildScheduleOption> activeTargetOptions = eventService.findActiveTargetOptions();
        model.addAttribute("activeTargetOptions", activeTargetOptions);
        model.addAttribute(
                "activeSelectedTargetCount",
                activeSelectedTargetCount(model, activeTargetOptions)
        );
    }

    private void addEditPageModel(Model model, EventDetail event) {
        model.addAttribute("multipleEventDates", false);
        model.addAttribute("event", event);
        model.addAttribute(
                "inactiveSelectedTargets",
                event.selectedTargets().stream()
                        .filter(target -> target.childStatus() != ChildStatus.ACTIVE)
                        .toList()
        );
        model.addAttribute(
                "activeSelectedTargetCount",
                activeSelectedTargetCount(model, event.activeTargetOptions())
        );
        addEnumOptions(model);
        addClosureWarning(model);
    }

    private void addClosureWarning(Model model) {
        Object formAttribute = model.getAttribute(FORM_ATTRIBUTE);
        if (!(formAttribute instanceof ScheduleEventForm.Edit form)
                || form.getEventDate() == null
                || form.getEventDate().getYear() < 1000
                || form.getEventDate().getYear() > 9999) {
            model.addAttribute("activeClosures", List.of());
            return;
        }

        List<FacilityClosureService.ActiveClosure> activeClosures =
                closureService.findActiveOn(form.getEventDate());
        if (activeClosures.isEmpty()) {
            form.setClosureConfirmed(false);
            form.setClosureConfirmedDate(null);
        } else if (!form.getEventDate().equals(form.getClosureConfirmedDate())) {
            form.setClosureConfirmed(false);
            form.setClosureConfirmedDate(form.getEventDate());
        }
        model.addAttribute("activeClosures", activeClosures);
    }

    private static void addEnumOptions(Model model) {
        model.addAttribute(
                "targetScopes",
                Arrays.asList(ScheduleEvent.TargetScope.values())
        );
    }

    private EventDetail findEditableDetail(long eventId) {
        EventDetail event = eventService.findDetail(eventId);
        if (!event.editable()) {
            throw new ScheduleNotFoundException();
        }
        return event;
    }

    private void rejectValidation(
            BindingResult bindingResult,
            ScheduleValidationException exception,
            Locale locale
    ) {
        bindingResult.reject(
                "scheduleEvent.invalid",
                validationMessage(exception, locale)
        );
    }

    private String validationMessage(
            ScheduleValidationException exception,
            Locale locale
    ) {
        String key = switch (exception.getReason()) {
            case EVENT_NOT_IN_FUTURE -> "scheduleEvent.validation.future";
            case INVALID_EVENT_TARGETS -> "scheduleEvent.validation.targetScope";
            case EVENT_ALREADY_STARTED -> "scheduleEvent.validation.started";
            case CLOSURE_CONFIRMATION_REQUIRED ->
                    "scheduleEvent.validation.closureConfirmation";
            case INVALID_EVENT -> "scheduleEvent.validation.invalid";
            default -> "scheduleEvent.validation.invalid";
        };
        return messages.get(key, locale);
    }

    private static ScheduleEventForm.Edit formFrom(EventDetail event) {
        ScheduleEventForm.Edit form = new ScheduleEventForm.Edit();
        form.setTitle(event.title());
        form.setEventDate(event.eventDate());
        form.setStartTime(event.startTime());
        form.setTargetScope(event.targetScope());
        form.setSelectedChildIds(event.selectedTargets().stream()
                .map(ScheduleEventService.SelectedTarget::childId)
                .toList());
        return form;
    }

    private static String detailRedirect(long eventId) {
        return "redirect:/admin/schedule/events/" + eventId;
    }

    private static String calendarRedirect(LocalDate eventDate) {
        return "redirect:/admin/schedule?date=" + eventDate;
    }

    private static long activeSelectedTargetCount(
            Model model,
            List<ChildScheduleOption> activeTargetOptions
    ) {
        Object formAttribute = model.getAttribute(FORM_ATTRIBUTE);
        if (!(formAttribute instanceof ScheduleEventForm form)) {
            return 0;
        }
        Set<Long> activeChildIds = activeTargetOptions.stream()
                .map(ChildScheduleOption::id)
                .collect(Collectors.toUnmodifiableSet());
        return form.getSelectedChildIds().stream()
                .distinct()
                .filter(activeChildIds::contains)
                .count();
    }
}
