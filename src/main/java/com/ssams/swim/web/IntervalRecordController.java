package com.ssams.swim.web;

import com.ssams.auth.security.SsamsPrincipal;
import com.ssams.global.web.SensitiveResponseHeaders;
import com.ssams.child.application.ChildRecordSelectionService;
import com.ssams.swim.application.IntervalRecordService;
import com.ssams.swim.application.SwimRecordNotFoundException;
import com.ssams.swim.application.SwimRecordValidationException;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseBody;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

@Controller
@RequestMapping("/records/interval")
public class IntervalRecordController {

    private static final String PATH = "/records/interval";
    private final IntervalRecordService results;

    private final ChildRecordSelectionService children;

    public IntervalRecordController(IntervalRecordService results, ChildRecordSelectionService children) {
        this.results = results;
        this.children = children;
    }

    @ModelAttribute
    void preventCaching(HttpServletResponse response) {
        SensitiveResponseHeaders.preventCaching(response);
    }

    @PostMapping(consumes = "application/json")
    @ResponseBody
    SavedResult save(@AuthenticationPrincipal SsamsPrincipal principal, @Valid @RequestBody ResultForm form) {
        long id = results.save(principal.getUserId(), form.toCommand());
        return new SavedResult(Long.toString(id), PATH + "/" + id);
    }

    @GetMapping
    String history(@AuthenticationPrincipal SsamsPrincipal principal, @RequestParam(defaultValue = "0") int page,
                   @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate performedOn,
                   @RequestParam(defaultValue = "") String childName, Model model) {
        String name = childName.strip();
        var history = results.findHistory(principal.getUserId(), page, performedOn, name);
        model.addAttribute("sessionHistory", history);
        model.addAttribute("historyPerformedOn", performedOn);
        model.addAttribute("historyChildName", name);
        model.addAttribute("sessionIntervals", history.stream().collect(Collectors.toMap(
                IntervalRecordService.Summary::id, item -> IntervalRecordTime.format(item.config().interval()))));
        model.addAttribute("recordReturnTo", historyPath(history.getNumber(), performedOn, name));
        if (history.hasPrevious()) model.addAttribute("sessionHistoryPrevious", historyPath(history.getNumber() - 1, performedOn, name));
        if (history.hasNext()) model.addAttribute("sessionHistoryNext", historyPath(history.getNumber() + 1, performedOn, name));
        return "swim/interval/manage";
    }

    @GetMapping("/session")
    String session(@AuthenticationPrincipal SsamsPrincipal principal, Model model) {
        model.addAttribute("sessionStudents", children.findActiveChildren());
        model.addAttribute("sessionOwnerId", principal.getUserId());
        model.addAttribute("recordReturnTo", PATH + "/session");
        return "swim/interval/session";
    }

    @GetMapping("/{id:[0-9]+}")
    String detail(@AuthenticationPrincipal SsamsPrincipal principal, @PathVariable long id, Model model) {
        var result = results.find(principal.getUserId(), id);
        model.addAttribute("sessionResult", result);
        model.addAttribute("sessionInterval", IntervalRecordTime.format(result.config().interval()));
        model.addAttribute("sessionRows", result.students().stream().map(student -> new StudentRow(student.name(),
                student.records().stream().map(round -> new RoundCell(round.status(), switch (round.status()) {
                    case "complete" -> IntervalRecordTime.formatElapsed(round.elapsedMs());
                    case "dns" -> "미출발";
                    default -> "미완주";
                })).toList(), IntervalRecordTime.formatElapsed(student.averageMs()))).toList());
        model.addAttribute("recordReturnTo", PATH + "/" + id);
        model.addAttribute("sessionHistoryPath", historyPath(0, result.performedOn(), ""));
        return "swim/interval/session-result";
    }

    @ExceptionHandler(SwimRecordNotFoundException.class)
    String notFound(HttpServletResponse response) {
        SensitiveResponseHeaders.preventCaching(response);
        response.setStatus(HttpStatus.NOT_FOUND.value());
        return "error/404";
    }

    @ExceptionHandler(SwimRecordValidationException.class)
    @ResponseBody
    ResponseEntity<Map<String, String>> invalidResult(SwimRecordValidationException exception, HttpServletResponse response) {
        SensitiveResponseHeaders.preventCaching(response);
        boolean conflict = exception.getReason() == SwimRecordValidationException.Reason.SUBMISSION_CONFLICT;
        return ResponseEntity.status(conflict ? HttpStatus.CONFLICT : HttpStatus.BAD_REQUEST)
                .body(Map.of("message", conflict ? "이미 저장된 세션과 결과가 다릅니다." : "세션 결과를 확인해 주세요."));
    }

    @ExceptionHandler({MethodArgumentNotValidException.class, HttpMessageNotReadableException.class,
            MethodArgumentTypeMismatchException.class})
    @ResponseBody
    ResponseEntity<Map<String, String>> malformedRequest(HttpServletResponse response) {
        SensitiveResponseHeaders.preventCaching(response);
        return ResponseEntity.badRequest().body(Map.of("message", "요청 내용을 확인해 주세요."));
    }

    private static String historyPath(int page, LocalDate performedOn, String childName) {
        return PATH + "?page=" + page + "&performedOn=" + (performedOn == null ? "" : performedOn)
                + "&childName=" + URLEncoder.encode(childName, StandardCharsets.UTF_8);
    }

    public record SavedResult(String id, String url) { }

    public record RoundCell(String status, String label) { }

    public record StudentRow(String name, List<RoundCell> records, String average) {
        @Override
        public String toString() { return "StudentRow{student=[REDACTED]}"; }
    }

    public record ResultForm(@NotBlank @Size(max = 36) String clientSessionId,
                             @NotNull @Positive Long completedAt,
                             @NotNull @Valid ConfigForm config,
                             @NotNull @Size(min = 1, max = 1000) List<@NotNull @Valid StudentForm> students) {
        IntervalRecordService.SaveCommand toCommand() {
            return new IntervalRecordService.SaveCommand(clientSessionId, completedAt,
                    new IntervalRecordService.Config(config.distance(), config.stroke(), config.interval(), config.repetitions()),
                    students.stream().map(student -> new IntervalRecordService.StudentCommand(student.id(),
                            student.records().stream().map(round -> new IntervalRecordService.RoundCommand(
                                    round.status(), round.start(), round.finish())).toList())).toList());
        }
        @Override
        public String toString() { return "ResultForm{session=[REDACTED]}"; }
    }

    public record ConfigForm(@NotNull Integer distance, @NotBlank @Size(max = 20) String stroke,
                             @NotNull Integer interval, @NotNull Integer repetitions) { }

    public record StudentForm(@NotBlank @Size(max = 19) String id,
                              @NotNull @Size(min = 1, max = 20) List<@NotNull @Valid RoundForm> records) {
        @Override
        public String toString() { return "StudentForm{student=[REDACTED]}"; }
    }

    public record RoundForm(@NotBlank @Size(max = 10) String status, Long start, Long finish) { }
}
