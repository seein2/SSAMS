package com.ssams.swim.web.parent;

import com.ssams.auth.security.SsamsPrincipal;
import com.ssams.child.application.ChildDashboardNotFoundException;
import com.ssams.child.application.ParentChildDashboard;
import com.ssams.child.application.UnavailableParentAccountException;
import com.ssams.global.web.SensitiveResponseHeaders;
import com.ssams.swim.application.ParentRecordService;
import com.ssams.swim.web.SwimRecordGraph;
import com.ssams.swim.application.SwimRecordValidationException;
import com.ssams.swim.domain.SwimStroke;
import com.ssams.swim.web.IntervalRecordTime;
import com.ssams.swim.web.SwimRecordTime;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.Page;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

import java.io.IOException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

@Controller
public class ParentRecordController {

    private static final Logger log = LoggerFactory.getLogger(ParentRecordController.class);
    private static final List<Integer> DISTANCES = List.of(25, 50, 100, 200);

    private final ParentRecordService records;

    public ParentRecordController(ParentRecordService records) {
        this.records = records;
    }

    @GetMapping("/parent/children/{childId}/records")
    String records(@PathVariable long childId,
                   @RequestParam(name = "tab", required = false) String rawTab,
                   @RequestParam(name = "stroke", required = false) String rawStroke,
                   @RequestParam(name = "distanceM", required = false) String rawDistance,
                   @RequestParam(name = "page", required = false) String rawPage,
                   @AuthenticationPrincipal SsamsPrincipal principal,
                   Model model, HttpServletResponse response) {
        SensitiveResponseHeaders.preventCaching(response);
        String tab = rawTab == null ? "main" : rawTab;
        if (!tab.equals("main") && !tab.equals("interval")) {
            throw new InvalidQueryException();
        }
        SwimStroke stroke = parseStroke(rawStroke);
        int distance = rawDistance == null ? 50 : parseNonNegativeInteger(rawDistance);
        int page = rawPage == null ? 0 : parseNonNegativeInteger(rawPage);
        if (!DISTANCES.contains(distance)) {
            throw new InvalidQueryException();
        }
        try {
            ParentChildDashboard dashboard;
            Page<?> history;
            String homePath = "/parent/children/" + childId;
            if (tab.equals("main")) {
                var main = records.findMain(principal.getUserId(), childId, stroke, distance, page);
                dashboard = main.dashboard();
                history = main.history();
                if (history.isEmpty() && history.getNumber() > 0) {
                    return "redirect:" + homePath + suffix(tab, stroke, distance, 0);
                }
                model.addAttribute("mainRecords", main);
                model.addAttribute("personalBestTime", SwimRecordTime.format(main.personalBestMs()));
                Map<Integer, String> times = new HashMap<>();
                main.history().forEach(entry -> times.put(entry.elapsedMs(), SwimRecordTime.format(entry.elapsedMs())));
                model.addAttribute("mainTimes", times);
                model.addAttribute("recordGraph", SwimRecordGraph.from(main.graph()));
            } else {
                var intervals = records.findIntervals(principal.getUserId(), childId, page);
                dashboard = intervals.dashboard();
                history = intervals.history();
                if (history.isEmpty() && history.getNumber() > 0) {
                    return "redirect:" + homePath + suffix(tab, stroke, distance, 0);
                }
                model.addAttribute("intervalRecords", intervals);
                Map<Integer, String> intervalsByDuration = new HashMap<>();
                Map<Long, String> elapsedTimes = new HashMap<>();
                intervals.history().stream().flatMap(day -> day.sessions().stream()).forEach(entry -> {
                    intervalsByDuration.put(entry.config().interval(), IntervalRecordTime.format(entry.config().interval()));
                    var student = entry.student();
                    if (student.averageMs() != null) {
                        elapsedTimes.put(student.averageMs(), IntervalRecordTime.formatElapsed(student.averageMs()));
                    }
                    student.records().stream().filter(round -> round.elapsedMs() != null).forEach(round ->
                            elapsedTimes.put(round.elapsedMs(), IntervalRecordTime.formatElapsed(round.elapsedMs())));
                });
                model.addAttribute("intervalTimes", intervalsByDuration);
                model.addAttribute("intervalElapsedTimes", elapsedTimes);
                model.addAttribute("intervalStrokeKeys", Map.of(
                        "자유형", "swim.stroke.FREESTYLE", "배영", "swim.stroke.BACKSTROKE",
                        "평영", "swim.stroke.BREASTSTROKE", "접영", "swim.stroke.BUTTERFLY",
                        "개인혼영", "swim.stroke.IM", "자유형 발차기", "interval.stroke.FREESTYLE_KICK"));
            }
            model.addAttribute("dashboard", dashboard);
            model.addAttribute("selectedChildId", childId);
            model.addAttribute("recordTab", tab);
            model.addAttribute("recordStroke", stroke);
            model.addAttribute("recordDistance", distance);
            model.addAttribute("recordStrokes", SwimStroke.values());
            model.addAttribute("recordDistances", DISTANCES);
            model.addAttribute("recordHistory", history);
            model.addAttribute("parentHomePath", homePath);
            model.addAttribute("parentRecordReturnTo", homePath + suffix(tab, stroke, distance, history.getNumber()));
            model.addAttribute("parentRecordSectionSuffix", suffix(tab, stroke, distance, 0));
            model.addAttribute("mainTabPath", homePath + suffix("main", stroke, distance, 0));
            model.addAttribute("intervalTabPath", homePath + suffix("interval", stroke, distance, 0));
            if (history.hasPrevious()) {
                model.addAttribute("historyPreviousPath", homePath + suffix(tab, stroke, distance, history.getNumber() - 1));
            }
            if (history.hasNext()) {
                model.addAttribute("historyNextPath", homePath + suffix(tab, stroke, distance, history.getNumber() + 1));
            }
        } catch (UnavailableParentAccountException exception) {
            throw new AccessDeniedException("Active parent account is required", exception);
        }
        return "swim/parent/records";
    }

    @ExceptionHandler(ChildDashboardNotFoundException.class)
    String childNotFound(HttpServletResponse response) {
        SensitiveResponseHeaders.preventCaching(response);
        response.setStatus(HttpStatus.NOT_FOUND.value());
        log.warn("security_event=parent_child_not_found");
        return "child/parent/not-found";
    }

    @ExceptionHandler({InvalidQueryException.class, SwimRecordValidationException.class,
            MethodArgumentTypeMismatchException.class})
    void badRequest(HttpServletResponse response) throws IOException {
        SensitiveResponseHeaders.preventCaching(response);
        response.sendError(HttpStatus.BAD_REQUEST.value());
    }

    private static SwimStroke parseStroke(String rawStroke) {
        if (rawStroke == null) {
            return SwimStroke.FREESTYLE;
        }
        try {
            return SwimStroke.valueOf(rawStroke);
        } catch (IllegalArgumentException exception) {
            throw new InvalidQueryException();
        }
    }

    private static int parseNonNegativeInteger(String value) {
        if (!value.matches("0|[1-9][0-9]{0,9}")) {
            throw new InvalidQueryException();
        }
        try {
            return Integer.parseInt(value);
        } catch (NumberFormatException exception) {
            throw new InvalidQueryException();
        }
    }

    private static String suffix(String tab, SwimStroke stroke, int distance, int page) {
        return "/records?tab=" + tab + "&stroke=" + stroke + "&distanceM=" + distance + "&page=" + page;
    }

    private static final class InvalidQueryException extends RuntimeException {
    }
}
