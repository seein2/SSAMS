package com.ssams.swim.web;

import com.ssams.auth.security.SsamsPrincipal;
import com.ssams.global.i18n.LocalizedMessages;
import com.ssams.global.web.SensitiveResponseHeaders;
import com.ssams.swim.application.SwimRecordNotFoundException;
import com.ssams.swim.application.SwimRecordService;
import com.ssams.swim.application.SwimRecordValidationException;
import com.ssams.swim.domain.SwimStroke;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.PositiveOrZero;
import org.springframework.beans.InvalidPropertyException;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.validation.BindingResult;
import org.springframework.web.bind.WebDataBinder;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.InitBinder;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseBody;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

import java.io.IOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

@Controller
@RequestMapping("/records/main")
public class SwimRecordController {

    private static final List<Integer> DISTANCES = List.of(25, 50, 100, 200);
    private static final String BATCH_FORM = "recordBatchForm";
    private static final String EDIT_FORM = "recordEditForm";
    private final SwimRecordService records;
    private final LocalizedMessages messages;

    public SwimRecordController(SwimRecordService records, LocalizedMessages messages) {
        this.records = records;
        this.messages = messages;
    }

    @InitBinder
    void bindRecordFields(WebDataBinder binder) {
        binder.setAutoGrowCollectionLimit(10_000);
        binder.setAllowedFields("measuredOn", "stroke", "distanceM", "childId", "expectedVersion", "time",
                "entries[*].childId", "entries[*].recordId", "entries[*].expectedVersion", "entries[*].time");
    }

    @GetMapping
    String register(
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate measuredOn,
            @RequestParam(defaultValue = "FREESTYLE") SwimStroke stroke,
            @RequestParam(defaultValue = "50") int distanceM,
            @RequestParam(defaultValue = "false") boolean fragment,
            Model model, HttpServletResponse response
    ) {
        SensitiveResponseHeaders.preventCaching(response);
        var register = records.findRegister(measuredOn == null ? records.today() : measuredOn, stroke, distanceM);
        model.addAttribute(BATCH_FORM, SwimRecordBatchForm.from(register));
        addRegisterModel(model, register);
        return fragment ? "swim/manage :: recordBatch" : "swim/manage";
    }

    @PostMapping
    String saveBatch(
            @AuthenticationPrincipal SsamsPrincipal principal,
            @Valid @ModelAttribute(BATCH_FORM) SwimRecordBatchForm form, BindingResult errors,
            Model model, HttpServletResponse response, RedirectAttributes redirect, Locale locale
    ) throws IOException {
        SensitiveResponseHeaders.preventCaching(response);
        if (form.getEntries() == null || form.getEntries().stream()
                .anyMatch(entry -> entry == null || entry.getChildId() <= 0)) {
            response.sendError(HttpStatus.BAD_REQUEST.value());
            return null;
        }
        validateBatchTimes(form, errors);
        if (!errors.hasErrors()) {
            try {
                records.saveBatch(principal.getUserId(), form.toCommand());
                redirect.addFlashAttribute("recordSuccess", messages.get("swim.save.success", locale));
                return "redirect:" + registerPath(form.getMeasuredOn(), form.getStroke(), form.getDistanceM());
            } catch (SwimRecordValidationException exception) {
                reject(errors, exception, true);
                response.setStatus(status(exception));
            }
        }
        if (response.getStatus() != HttpStatus.CONFLICT.value()) {
            response.setStatus(HttpStatus.BAD_REQUEST.value());
        }
        addRegisterModel(model, safeRegister(form));
        model.addAttribute("recordConflict", response.getStatus() == HttpStatus.CONFLICT.value());
        return "swim/manage";
    }

    @GetMapping("/history")
    String history(
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate measuredOn,
            @RequestParam(defaultValue = "") String childName,
            @RequestParam(required = false) Integer distanceM,
            @RequestParam(required = false) SwimStroke stroke,
            Model model, HttpServletResponse response
    ) {
        SensitiveResponseHeaders.preventCaching(response);
        String name = childName.strip();
        var history = records.findHistory(page, measuredOn, name, distanceM, stroke);
        Map<Long, String> times = new HashMap<>();
        history.forEach(record -> times.put(record.id(), SwimRecordTime.format(record.elapsedMs())));
        model.addAttribute("recordHistory", history);
        model.addAttribute("recordTimes", times);
        model.addAttribute("historyMeasuredOn", measuredOn);
        model.addAttribute("historyChildName", name);
        model.addAttribute("historyDistanceM", distanceM);
        model.addAttribute("historyStroke", stroke);
        model.addAttribute("recordReturnTo", historyPath(history.getNumber(), measuredOn, name, distanceM, stroke));
        if (history.hasPrevious()) {
            model.addAttribute("recordHistoryPrevious", historyPath(history.getNumber() - 1,
                    measuredOn, name, distanceM, stroke));
        }
        if (history.hasNext()) {
            model.addAttribute("recordHistoryNext", historyPath(history.getNumber() + 1,
                    measuredOn, name, distanceM, stroke));
        }
        addOptions(model);
        return "swim/history";
    }

    @GetMapping("/{recordId}/edit")
    String edit(@PathVariable long recordId, Model model, HttpServletResponse response) {
        SensitiveResponseHeaders.preventCaching(response);
        var record = records.find(recordId);
        model.addAttribute(EDIT_FORM, SwimRecordEditForm.from(record));
        addDetailModel(model, record, "edit");
        return "swim/edit";
    }

    @PostMapping("/{recordId}/edit")
    String update(
            @PathVariable long recordId, @AuthenticationPrincipal SsamsPrincipal principal,
            @Valid @ModelAttribute(EDIT_FORM) SwimRecordEditForm form, BindingResult errors,
            Model model, HttpServletResponse response, RedirectAttributes redirect, Locale locale
    ) {
        SensitiveResponseHeaders.preventCaching(response);
        validateTime(errors, "time", form.getTime(), false);
        if (!errors.hasErrors()) {
            try {
                records.update(principal.getUserId(), recordId, form.toCommand());
                redirect.addFlashAttribute("recordSuccess", messages.get("swim.update.success", locale));
                return "redirect:/records/main/history";
            } catch (SwimRecordValidationException exception) {
                reject(errors, exception, false);
                response.setStatus(status(exception));
            }
        }
        if (response.getStatus() != HttpStatus.CONFLICT.value()) {
            response.setStatus(HttpStatus.BAD_REQUEST.value());
        }
        try {
            addDetailModel(model, records.find(recordId), "edit");
        } catch (SwimRecordNotFoundException exception) {
            if (response.getStatus() != HttpStatus.CONFLICT.value()) {
                throw exception;
            }
            model.addAttribute("missingRecordForm", form);
            model.addAttribute("missingRecordEdit", true);
            model.addAttribute("recordReturnTo", "/records/main/history");
            return "swim/missing";
        }
        model.addAttribute("recordConflict", response.getStatus() == HttpStatus.CONFLICT.value());
        return "swim/edit";
    }

    @GetMapping("/{recordId}/delete")
    String confirmDelete(@PathVariable long recordId, Model model, HttpServletResponse response) {
        SensitiveResponseHeaders.preventCaching(response);
        var record = records.find(recordId);
        model.addAttribute("recordDeleteForm", new DeleteForm(record.childId(), record.version()));
        addDetailModel(model, record, "delete");
        return "swim/delete";
    }

    @PostMapping(value = "/{recordId}/edit", params = "inline", produces = MediaType.APPLICATION_JSON_VALUE)
    @ResponseBody
    ResponseEntity<InlineResult> updateInline(
            @PathVariable long recordId, @AuthenticationPrincipal SsamsPrincipal principal,
            @Valid @ModelAttribute(EDIT_FORM) SwimRecordEditForm form, BindingResult errors,
            HttpServletResponse response, Locale locale
    ) {
        SensitiveResponseHeaders.preventCaching(response);
        validateTime(errors, "time", form.getTime(), false);
        if (errors.hasErrors()) {
            return inlineError(HttpStatus.BAD_REQUEST.value(), messages.get(errors.getAllErrors().getFirst(), locale));
        }
        try {
            var command = form.toCommand();
            // 저장 트랜잭션의 버전을 반환해 다른 사용자의 후속 변경 버전과 섞이지 않게 한다.
            long version = records.update(principal.getUserId(), recordId, command);
            String personalBest = SwimRecordTime.format(records.findPersonalBest(
                    command.childId(), command.stroke(), command.distanceM()));
            return ResponseEntity.ok(new InlineResult(messages.get("swim.update.success", locale),
                    SwimRecordTime.format(command.elapsedMs()), version, personalBest));
        } catch (SwimRecordValidationException exception) {
            return inlineError(status(exception), messages.get("swim.error." + exception.getReason().name(), locale));
        }
    }

    @PostMapping(value = "/{recordId}/delete", params = "inline", produces = MediaType.APPLICATION_JSON_VALUE)
    @ResponseBody
    ResponseEntity<InlineResult> deleteInline(
            @PathVariable long recordId, @AuthenticationPrincipal SsamsPrincipal principal,
            @Valid @ModelAttribute("recordDeleteForm") DeleteForm form, BindingResult errors,
            HttpServletResponse response, Locale locale
    ) {
        SensitiveResponseHeaders.preventCaching(response);
        if (errors.hasErrors()) {
            return inlineError(HttpStatus.BAD_REQUEST.value(), messages.get("swim.error.INVALID_INPUT", locale));
        }
        try {
            var record = records.find(recordId);
            records.delete(principal.getUserId(), recordId, form.getChildId(), form.getExpectedVersion());
            String personalBest = SwimRecordTime.format(records.findPersonalBest(
                    record.childId(), record.stroke(), record.distanceM()));
            return ResponseEntity.ok(new InlineResult(messages.get("swim.delete.success", locale),
                    "", null, personalBest));
        } catch (SwimRecordValidationException exception) {
            return inlineError(status(exception), messages.get("swim.error." + exception.getReason().name(), locale));
        } catch (SwimRecordNotFoundException exception) {
            return inlineError(HttpStatus.CONFLICT.value(), messages.get("swim.error.STALE_RECORD", locale));
        }
    }

    @PostMapping("/{recordId}/delete")
    String delete(
            @PathVariable long recordId, @AuthenticationPrincipal SsamsPrincipal principal,
            @Valid @ModelAttribute("recordDeleteForm") DeleteForm form, BindingResult errors,
            Model model, HttpServletResponse response, RedirectAttributes redirect, Locale locale
    ) {
        SensitiveResponseHeaders.preventCaching(response);
        if (!errors.hasErrors()) {
            try {
                records.delete(principal.getUserId(), recordId, form.getChildId(), form.getExpectedVersion());
                redirect.addFlashAttribute("recordSuccess", messages.get("swim.delete.success", locale));
                return "redirect:/records/main/history";
            } catch (SwimRecordValidationException exception) {
                reject(errors, exception, false);
                response.setStatus(status(exception));
            }
        }
        if (response.getStatus() != HttpStatus.CONFLICT.value()) {
            response.setStatus(HttpStatus.BAD_REQUEST.value());
        }
        try {
            addDetailModel(model, records.find(recordId), "delete");
        } catch (SwimRecordNotFoundException exception) {
            if (response.getStatus() != HttpStatus.CONFLICT.value()) {
                throw exception;
            }
            model.addAttribute("missingRecordForm", form);
            model.addAttribute("missingRecordEdit", false);
            model.addAttribute("recordReturnTo", "/records/main/history");
            return "swim/missing";
        }
        model.addAttribute("recordConflict", response.getStatus() == HttpStatus.CONFLICT.value());
        return "swim/delete";
    }

    @ExceptionHandler(SwimRecordNotFoundException.class)
    String notFound(HttpServletResponse response) {
        SensitiveResponseHeaders.preventCaching(response);
        response.setStatus(HttpStatus.NOT_FOUND.value());
        return "error/404";
    }

    @ExceptionHandler({SwimRecordValidationException.class, MethodArgumentTypeMismatchException.class,
            InvalidPropertyException.class})
    void badRequest(HttpServletResponse response) throws IOException {
        SensitiveResponseHeaders.preventCaching(response);
        response.sendError(HttpStatus.BAD_REQUEST.value());
    }

    private static void validateBatchTimes(SwimRecordBatchForm form, BindingResult errors) {
        for (int index = 0; index < form.getEntries().size(); index++) {
            var entry = form.getEntries().get(index);
            validateTime(errors, "entries[" + index + "].time", entry.getTime(), true);
        }
    }

    private static void validateTime(BindingResult errors, String field, String value, boolean allowBlank) {
        if (errors.hasFieldErrors(field)) {
            return;
        }
        try {
            if (SwimRecordTime.parse(value) == null && !allowBlank) {
                errors.rejectValue(field, "validation.swim.time.required");
            }
        } catch (IllegalArgumentException exception) {
            errors.rejectValue(field, "validation.swim.time.format");
        }
    }

    private static void reject(BindingResult errors, SwimRecordValidationException exception, boolean batch) {
        String key = "swim.error." + exception.getReason().name();
        Integer index = exception.getEntryIndex();
        if (batch && index != null && index >= 0) {
            var form = (SwimRecordBatchForm) errors.getTarget();
            if (form != null && index < form.getEntries().size()) {
                errors.rejectValue("entries[" + index + "].time", key);
                return;
            }
        }
        errors.reject(key);
    }

    private SwimRecordService.Register safeRegister(SwimRecordBatchForm form) {
        LocalDate today = records.today();
        LocalDate date = form.getMeasuredOn();
        if (date == null || date.isAfter(today) || date.isBefore(LocalDate.of(1000, 1, 1))) {
            date = today;
        }
        SwimStroke stroke = form.getStroke() == null ? SwimStroke.FREESTYLE : form.getStroke();
        int distance = form.getDistanceM() != null && DISTANCES.contains(form.getDistanceM())
                ? form.getDistanceM() : 50;
        return records.findRegister(date, stroke, distance);
    }

    private void addRegisterModel(Model model, SwimRecordService.Register register) {
        Map<Long, SwimRecordService.StudentRow> students = new HashMap<>();
        Map<Long, String> initialTimes = new HashMap<>();
        Map<Long, String> personalBests = new HashMap<>();
        for (var student : register.students()) {
            students.put(student.childId(), student);
            initialTimes.put(student.childId(), SwimRecordTime.format(student.elapsedMs()));
            personalBests.put(student.childId(), SwimRecordTime.format(student.personalBestMs()));
        }
        model.addAttribute("recordRegister", register);
        model.addAttribute("recordStudents", students);
        model.addAttribute("recordInitialTimes", initialTimes);
        model.addAttribute("recordPersonalBests", personalBests);
        model.addAttribute("recordReturnTo", registerPath(register.measuredOn(), register.stroke(), register.distanceM()));
        addOptions(model);
    }

    private void addDetailModel(Model model, SwimRecordService.RecordDetail record, String action) {
        model.addAttribute("record", record);
        model.addAttribute("recordTime", SwimRecordTime.format(record.elapsedMs()));
        model.addAttribute("recordReturnTo", "/records/main/" + record.id() + "/" + action);
        addOptions(model);
    }

    private void addOptions(Model model) {
        model.addAttribute("recordStrokes", SwimStroke.values());
        model.addAttribute("recordDistances", DISTANCES);
        model.addAttribute("recordToday", records.today());
    }

    private static int status(SwimRecordValidationException exception) {
        return exception.getReason() == SwimRecordValidationException.Reason.STALE_RECORD
                ? HttpStatus.CONFLICT.value() : HttpStatus.BAD_REQUEST.value();
    }

    private static ResponseEntity<InlineResult> inlineError(int status, String message) {
        return ResponseEntity.status(status).body(new InlineResult(message, null, null, null));
    }

    private static String registerPath(LocalDate date, SwimStroke stroke, int distance) {
        return "/records/main?measuredOn=" + date + "&stroke=" + stroke.name() + "&distanceM=" + distance;
    }

    private static String historyPath(int page, LocalDate date, String name, Integer distance, SwimStroke stroke) {
        return "/records/main/history?page=" + page
                + "&measuredOn=" + (date == null ? "" : date)
                + "&childName=" + URLEncoder.encode(name, StandardCharsets.UTF_8)
                + "&distanceM=" + (distance == null ? "" : distance)
                + "&stroke=" + (stroke == null ? "" : stroke.name());
    }

    public record InlineResult(String message, String time, Long version, String personalBest) {
        @Override
        public String toString() { return "InlineResult{record=[REDACTED]}"; }
    }

    public static class DeleteForm {
        @Positive
        private long childId;
        @NotNull
        @PositiveOrZero
        private Long expectedVersion;

        public DeleteForm() { }
        DeleteForm(long childId, Long expectedVersion) {
            this.childId = childId;
            this.expectedVersion = expectedVersion;
        }
        public long getChildId() { return childId; }
        public void setChildId(long childId) { this.childId = childId; }
        public Long getExpectedVersion() { return expectedVersion; }
        public void setExpectedVersion(Long expectedVersion) { this.expectedVersion = expectedVersion; }
        @Override
        public String toString() { return "DeleteForm{record=[REDACTED]}"; }
    }
}
