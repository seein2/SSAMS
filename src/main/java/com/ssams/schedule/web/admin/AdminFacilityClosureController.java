package com.ssams.schedule.web.admin;

import com.ssams.global.i18n.LocalizedMessages;
import com.ssams.global.web.SensitiveResponseHeaders;
import com.ssams.schedule.application.FacilityClosureService;
import com.ssams.schedule.application.ScheduleNotFoundException;
import com.ssams.schedule.application.ScheduleValidationException;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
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
import java.time.Clock;
import java.time.DateTimeException;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneId;
import java.util.List;
import java.util.Locale;

@Controller
@RequestMapping("/admin/schedule/closures")
public class AdminFacilityClosureController {

    private static final String VIEW = "schedule/admin/closures";
    private static final String FORM_ATTRIBUTE = "customClosureForm";
    private static final ZoneId BUSINESS_ZONE = ZoneId.of("Asia/Seoul");

    private final FacilityClosureService closureService;
    private final LocalizedMessages messages;
    private final Clock clock;

    public AdminFacilityClosureController(
            FacilityClosureService closureService,
            LocalizedMessages messages,
            Clock clock
    ) {
        this.closureService = closureService;
        this.messages = messages;
        this.clock = clock;
    }

    @GetMapping
    String closures(
            @RequestParam(required = false)
            @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date,
            Model model,
            HttpServletResponse response
    ) {
        SensitiveResponseHeaders.preventCaching(response);
        LocalDate today = LocalDate.now(clock.withZone(BUSINESS_ZONE));
        LocalDate focusDate = date == null ? today : requireSupportedDate(date);
        YearMonth displayMonth = YearMonth.from(focusDate);
        ClosureMonth closureMonth = new ClosureMonth(
                focusDate,
                displayMonth,
                adjacentMonthDate(displayMonth, -1),
                adjacentMonthDate(displayMonth, 1),
                closureService.findActiveCustomBetween(
                        displayMonth.atDay(1),
                        displayMonth.atEndOfMonth()
                )
        );
        model.addAttribute("closureMonth", closureMonth);
        model.addAttribute("scheduleClosureReturnTo", closureReturnTo(focusDate));
        if (!model.containsAttribute(FORM_ATTRIBUTE)) {
            CustomClosureForm form = new CustomClosureForm();
            form.setClosureDate(focusDate);
            model.addAttribute(FORM_ATTRIBUTE, form);
        }
        return VIEW;
    }

    @PostMapping
    String createClosure(
            @Valid @ModelAttribute(FORM_ATTRIBUTE) CustomClosureForm form,
            BindingResult bindingResult,
            @RequestParam(required = false)
            @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate returnDate,
            RedirectAttributes redirectAttributes,
            HttpServletResponse response,
            Locale locale
    ) {
        SensitiveResponseHeaders.preventCaching(response);
        if (!bindingResult.hasErrors()) {
            try {
                closureService.createCustom(form.getClosureDate(), form.getName());
                addSuccess(
                        redirectAttributes,
                        "scheduleCalendar.closure.create.success",
                        locale
                );
                return closureRedirect(returnDate);
            } catch (ScheduleValidationException exception) {
                rejectClosure(bindingResult, exception, locale);
            }
        }
        preserveFormErrors(form, bindingResult, redirectAttributes, locale);
        return closureRedirect(returnDate);
    }

    @PostMapping("/{closureId}")
    String updateClosure(
            @PathVariable long closureId,
            @Valid @ModelAttribute("customClosureEditForm") CustomClosureForm form,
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
                    "scheduleCalendar.closure.invalid",
                    locale
            );
            return closureRedirect(returnDate);
        }
        try {
            closureService.updateCustom(closureId, form.getClosureDate(), form.getName());
            addSuccess(
                    redirectAttributes,
                    "scheduleCalendar.closure.update.success",
                    locale
            );
        } catch (ScheduleValidationException exception) {
            addClosureError(redirectAttributes, exception, locale);
        }
        return closureRedirect(returnDate);
    }

    @PostMapping("/{closureId}/deactivate")
    String deactivateClosure(
            @PathVariable long closureId,
            @RequestParam(required = false)
            @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate returnDate,
            RedirectAttributes redirectAttributes,
            HttpServletResponse response,
            Locale locale
    ) {
        SensitiveResponseHeaders.preventCaching(response);
        closureService.deactivateCustom(closureId);
        addSuccess(
                redirectAttributes,
                "scheduleCalendar.closure.delete.success",
                locale
        );
        return closureRedirect(returnDate);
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

    private void rejectClosure(
            BindingResult bindingResult,
            ScheduleValidationException exception,
            Locale locale
    ) {
        String key = closureErrorKey(exception);
        bindingResult.reject(key, messages.get(key, locale));
    }

    private void addClosureError(
            RedirectAttributes redirectAttributes,
            ScheduleValidationException exception,
            Locale locale
    ) {
        String key = closureErrorKey(exception);
        redirectAttributes.addFlashAttribute("scheduleError", messages.get(key, locale));
    }

    private static String closureErrorKey(ScheduleValidationException exception) {
        return exception.getReason()
                == ScheduleValidationException.Reason.DUPLICATE_CUSTOM_DATE
                ? "scheduleCalendar.closure.duplicate"
                : "scheduleCalendar.closure.invalid";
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

    private void preserveFormErrors(
            CustomClosureForm form,
            BindingResult bindingResult,
            RedirectAttributes redirectAttributes,
            Locale locale
    ) {
        redirectAttributes.addFlashAttribute(FORM_ATTRIBUTE, form);
        redirectAttributes.addFlashAttribute(
                BindingResult.MODEL_KEY_PREFIX + FORM_ATTRIBUTE,
                bindingResult
        );
        addFormError(
                redirectAttributes,
                bindingResult,
                "scheduleCalendar.closure.invalid",
                locale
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

    private static LocalDate requireSupportedDate(LocalDate date) {
        if (date.getYear() < 1000 || date.getYear() > 9999) {
            throw new ScheduleValidationException(ScheduleValidationException.Reason.INVALID_DATE);
        }
        return date;
    }

    private static LocalDate adjacentMonthDate(YearMonth displayMonth, long months) {
        try {
            YearMonth adjacentMonth = displayMonth.plusMonths(months);
            if (adjacentMonth.getYear() < 1000 || adjacentMonth.getYear() > 9999) {
                return displayMonth.atDay(1);
            }
            return adjacentMonth.atDay(1);
        } catch (DateTimeException exception) {
            return displayMonth.atDay(1);
        }
    }

    private static String closureReturnTo(LocalDate date) {
        return "/admin/schedule/closures?date=" + date;
    }

    private static String closureRedirect(LocalDate returnDate) {
        if (returnDate == null || returnDate.getYear() < 1000 || returnDate.getYear() > 9999) {
            return "redirect:/admin/schedule/closures";
        }
        return "redirect:" + closureReturnTo(returnDate);
    }

    public record ClosureMonth(
            LocalDate focusDate,
            YearMonth displayMonth,
            LocalDate previousMonthDate,
            LocalDate nextMonthDate,
            List<FacilityClosureService.ActiveClosure> closures
    ) {

        public ClosureMonth {
            closures = List.copyOf(closures);
        }
    }

    public static final class CustomClosureForm {

        @NotNull(message = "{validation.customClosure.date.required}")
        @DateTimeFormat(iso = DateTimeFormat.ISO.DATE)
        private LocalDate closureDate;

        @NotBlank(message = "{validation.customClosure.name.required}")
        @Size(max = 100, message = "{validation.customClosure.name.size}")
        private String name;

        public LocalDate getClosureDate() {
            return closureDate;
        }

        public void setClosureDate(LocalDate closureDate) {
            this.closureDate = closureDate;
        }

        public String getName() {
            return name;
        }

        public void setName(String name) {
            this.name = name == null ? null : name.strip();
        }
    }
}
