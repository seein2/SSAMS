package com.ssams.swim.web;

import com.ssams.auth.security.SsamsPrincipal;
import com.ssams.child.application.ChildRecordSelectionService;
import com.ssams.global.i18n.LocalizedMessages;
import com.ssams.global.web.SensitiveResponseHeaders;
import com.ssams.swim.application.IntervalRecordService;
import com.ssams.swim.application.SwimRecordNotFoundException;
import com.ssams.swim.application.SwimRecordValidationException;
import com.ssams.swim.domain.IntervalStroke;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import org.springframework.beans.InvalidPropertyException;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.validation.BindingResult;
import org.springframework.web.bind.MissingServletRequestParameterException;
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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

@Controller
@RequestMapping("/records/interval")
public class IntervalRecordController {

    private static final List<Integer> DISTANCES = List.of(25, 50, 100, 200);
    private final IntervalRecordService records;
    private final ChildRecordSelectionService children;
    private final LocalizedMessages messages;

    public IntervalRecordController(IntervalRecordService records, ChildRecordSelectionService children,
                                    LocalizedMessages messages) {
        this.records = records;
        this.children = children;
        this.messages = messages;
    }

    @InitBinder
    void bindFields(WebDataBinder binder) {
        binder.setAutoGrowCollectionLimit(10_000);
        binder.setAllowedFields("submissionToken", "performedOn", "stroke", "distanceM", "targetInterval",
                "plannedRepetitions", "childIds", "childIds[*]", "childId", "expectedVersion");
    }

    @GetMapping
    String register(Model model, HttpServletResponse response) {
        SensitiveResponseHeaders.preventCaching(response);
        var form = IntervalRecordForm.Batch.create(records.today());
        model.addAttribute("intervalBatchForm", form);
        addRegisterModel(model, form);
        return "swim/interval/manage";
    }

    @GetMapping("/session")
    String session(@AuthenticationPrincipal SsamsPrincipal principal, Model model, HttpServletResponse response) {
        SensitiveResponseHeaders.preventCaching(response);
        model.addAttribute("sessionStudents", children.findActiveChildren());
        model.addAttribute("sessionOwnerId", principal.getUserId());
        model.addAttribute("recordReturnTo", "/records/interval/session");
        return "swim/interval/session";
    }

    @PostMapping
    String saveBatch(@AuthenticationPrincipal SsamsPrincipal principal,
                     @Valid @ModelAttribute("intervalBatchForm") IntervalRecordForm.Batch form, BindingResult errors,
                     Model model, HttpServletResponse response, RedirectAttributes redirect, Locale locale) {
        SensitiveResponseHeaders.preventCaching(response);
        validateCommonFields(form, errors);
        if (!errors.hasErrors()) {
            try {
                int saved = records.saveBatch(principal.getUserId(), form.toCommand());
                redirect.addFlashAttribute("intervalSuccess", messages.get(
                        saved == 0 ? "interval.save.replayed" : "interval.save.success", locale));
                return "redirect:/records/interval";
            } catch (SwimRecordValidationException exception) {
                reject(errors, exception, response);
            }
        }
        badRequestUnlessConflict(response);
        addRegisterModel(model, form);
        return "swim/interval/manage";
    }

    @GetMapping("/students")
    @ResponseBody
    List<String> students(@RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate performedOn,
                          HttpServletResponse response) {
        SensitiveResponseHeaders.preventCaching(response);
        return records.findStudents(performedOn).stream().map(child -> Long.toString(child.id())).toList();
    }

    @GetMapping("/history")
    String history(@RequestParam(defaultValue = "0") int page,
                   @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate performedOn,
                   @RequestParam(defaultValue = "") String childName,
                   @RequestParam(required = false) Integer distanceM,
                   @RequestParam(required = false) IntervalStroke stroke,
                   Model model, HttpServletResponse response) {
        SensitiveResponseHeaders.preventCaching(response);
        String name = childName.strip();
        var history = records.findHistory(page, performedOn, name, distanceM, stroke);
        Map<Long, String> times = new HashMap<>();
        history.forEach(record -> times.put(record.id(), IntervalRecordTime.format(record.targetIntervalMs())));
        model.addAttribute("intervalHistory", history);
        model.addAttribute("intervalTimes", times);
        model.addAttribute("historyPerformedOn", performedOn);
        model.addAttribute("historyChildName", name);
        model.addAttribute("historyDistanceM", distanceM);
        model.addAttribute("historyStroke", stroke);
        model.addAttribute("recordReturnTo", historyPath(history.getNumber(), performedOn, name, distanceM, stroke));
        if (history.hasPrevious()) {
            model.addAttribute("intervalHistoryPrevious", historyPath(history.getNumber() - 1,
                    performedOn, name, distanceM, stroke));
        }
        if (history.hasNext()) {
            model.addAttribute("intervalHistoryNext", historyPath(history.getNumber() + 1,
                    performedOn, name, distanceM, stroke));
        }
        addOptions(model);
        return "swim/interval/history";
    }

    @GetMapping("/{recordId}/edit")
    String edit(@PathVariable long recordId, Model model, HttpServletResponse response) {
        SensitiveResponseHeaders.preventCaching(response);
        var record = records.find(recordId);
        model.addAttribute("intervalEditForm", IntervalRecordForm.Edit.from(record));
        addDetailModel(model, record, "edit");
        return "swim/interval/edit";
    }

    @PostMapping("/{recordId}/edit")
    String update(@PathVariable long recordId, @AuthenticationPrincipal SsamsPrincipal principal,
                  @Valid @ModelAttribute("intervalEditForm") IntervalRecordForm.Edit form, BindingResult errors,
                  Model model, HttpServletResponse response, RedirectAttributes redirect, Locale locale) {
        SensitiveResponseHeaders.preventCaching(response);
        validateCommonFields(form, errors);
        if (!errors.hasErrors()) {
            try {
                records.update(principal.getUserId(), recordId, form.toCommand());
                redirect.addFlashAttribute("intervalSuccess", messages.get("interval.update.success", locale));
                return "redirect:/records/interval/history";
            } catch (SwimRecordValidationException exception) {
                reject(errors, exception, response);
            }
        }
        badRequestUnlessConflict(response);
        return errorDetail(model, response, recordId, form, "edit");
    }

    @GetMapping("/{recordId}/delete")
    String confirmDelete(@PathVariable long recordId, Model model, HttpServletResponse response) {
        SensitiveResponseHeaders.preventCaching(response);
        var record = records.find(recordId);
        model.addAttribute("intervalDeleteForm", new IntervalRecordForm.Delete(record.childId(), record.version()));
        addDetailModel(model, record, "delete");
        return "swim/interval/delete";
    }

    @PostMapping("/{recordId}/delete")
    String delete(@PathVariable long recordId, @AuthenticationPrincipal SsamsPrincipal principal,
                  @Valid @ModelAttribute("intervalDeleteForm") IntervalRecordForm.Delete form, BindingResult errors,
                  Model model, HttpServletResponse response, RedirectAttributes redirect, Locale locale) {
        SensitiveResponseHeaders.preventCaching(response);
        if (!errors.hasErrors()) {
            try {
                records.delete(principal.getUserId(), recordId, form.getChildId(), form.getExpectedVersion());
                redirect.addFlashAttribute("intervalSuccess", messages.get("interval.delete.success", locale));
                return "redirect:/records/interval/history";
            } catch (SwimRecordValidationException exception) {
                reject(errors, exception, response);
            }
        }
        badRequestUnlessConflict(response);
        return errorDetail(model, response, recordId, form, "delete");
    }

    @ExceptionHandler(SwimRecordNotFoundException.class)
    String notFound(HttpServletResponse response) {
        SensitiveResponseHeaders.preventCaching(response);
        response.setStatus(HttpStatus.NOT_FOUND.value());
        return "error/404";
    }

    @ExceptionHandler({SwimRecordValidationException.class, MethodArgumentTypeMismatchException.class,
            MissingServletRequestParameterException.class, InvalidPropertyException.class})
    void badRequest(HttpServletResponse response) throws IOException {
        SensitiveResponseHeaders.preventCaching(response);
        response.sendError(HttpStatus.BAD_REQUEST.value());
    }

    private String errorDetail(Model model, HttpServletResponse response, long recordId, Object form, String action) {
        boolean conflict = response.getStatus() == HttpStatus.CONFLICT.value();
        try {
            addDetailModel(model, records.find(recordId), action);
        } catch (SwimRecordNotFoundException exception) {
            if (!conflict) {
                throw exception;
            }
            model.addAttribute("missingIntervalForm", form);
            model.addAttribute("missingIntervalEdit", action.equals("edit"));
            model.addAttribute("recordReturnTo", "/records/interval/history");
            return "swim/interval/missing";
        }
        model.addAttribute("intervalConflict", conflict);
        return "swim/interval/" + action;
    }

    private static void validateCommonFields(IntervalRecordForm form, BindingResult errors) {
        if (!errors.hasFieldErrors("distanceM") && form.getDistanceM() != null
                && !DISTANCES.contains(form.getDistanceM())) {
            errors.rejectValue("distanceM", "validation.swim.distance.required");
        }
        if (errors.hasFieldErrors("targetInterval")) {
            return;
        }
        try {
            if (IntervalRecordTime.parse(form.getTargetInterval()) == null) {
                errors.rejectValue("targetInterval", "validation.interval.time.required");
            }
        } catch (IllegalArgumentException exception) {
            errors.rejectValue("targetInterval", "validation.interval.time.format");
        }
    }

    private static void reject(BindingResult errors, SwimRecordValidationException exception,
                               HttpServletResponse response) {
        errors.reject("interval.error." + exception.getReason().name());
        if (exception.getReason() == SwimRecordValidationException.Reason.STALE_RECORD
                || exception.getReason() == SwimRecordValidationException.Reason.SUBMISSION_CONFLICT) {
            response.setStatus(HttpStatus.CONFLICT.value());
        }
    }

    private static void badRequestUnlessConflict(HttpServletResponse response) {
        if (response.getStatus() != HttpStatus.CONFLICT.value()) {
            response.setStatus(HttpStatus.BAD_REQUEST.value());
        }
    }

    private void addRegisterModel(Model model, IntervalRecordForm.Batch form) {
        Map<Long, ChildRecordSelectionService.Option> students = new LinkedHashMap<>();
        List<ChildRecordSelectionService.Option> activeStudents;
        try {
            activeStudents = records.findStudents(form.getPerformedOn());
        } catch (SwimRecordValidationException exception) {
            activeStudents = records.findStudents(records.today());
        }
        activeStudents.forEach(child -> students.put(child.id(), child));
        List<Long> selected = form.getChildIds() == null ? List.of()
                : form.getChildIds().stream().filter(Objects::nonNull).distinct().toList();
        children.findChildrenById(selected.stream().filter(id -> id > 0).toList())
                .forEach(students::putIfAbsent);
        model.addAttribute("intervalStudents", List.copyOf(students.values()));
        model.addAttribute("intervalUnavailableIds", selected.stream().filter(id -> !students.containsKey(id)).toList());
        model.addAttribute("recordReturnTo", "/records/interval");
        addOptions(model);
    }

    private void addDetailModel(Model model, IntervalRecordService.RecordDetail record, String action) {
        model.addAttribute("intervalRecord", record);
        model.addAttribute("intervalTime", IntervalRecordTime.format(record.targetIntervalMs()));
        model.addAttribute("recordReturnTo", "/records/interval/" + record.id() + "/" + action);
        addOptions(model);
    }

    private void addOptions(Model model) {
        model.addAttribute("intervalStrokes", IntervalStroke.values());
        model.addAttribute("recordDistances", DISTANCES);
        model.addAttribute("recordToday", records.today());
    }

    private static String historyPath(int page, LocalDate date, String name, Integer distance, IntervalStroke stroke) {
        return "/records/interval/history?page=" + page
                + "&performedOn=" + (date == null ? "" : date)
                + "&childName=" + URLEncoder.encode(name, StandardCharsets.UTF_8)
                + "&distanceM=" + (distance == null ? "" : distance)
                + "&stroke=" + (stroke == null ? "" : stroke.name());
    }
}
