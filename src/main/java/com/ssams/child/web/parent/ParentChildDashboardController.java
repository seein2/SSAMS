package com.ssams.child.web.parent;

import com.ssams.auth.security.SsamsPrincipal;
import com.ssams.child.application.ChildDashboardNotFoundException;
import com.ssams.child.application.ParentChildDashboard;
import com.ssams.child.application.ParentChildDashboardService;
import com.ssams.child.application.UnavailableParentAccountException;
import com.ssams.content.application.ParentNoticeService;
import com.ssams.global.web.SensitiveResponseHeaders;
import com.ssams.schedule.application.ParentScheduleCalendarService;
import com.ssams.swim.application.ParentRecordService;
import com.ssams.swim.application.SwimRecordValidationException;
import com.ssams.swim.domain.SwimRecord;
import com.ssams.swim.domain.SwimStroke;
import com.ssams.swim.web.SwimRecordGraph;
import com.ssams.swim.web.SwimRecordTime;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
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

@Controller
public class ParentChildDashboardController {

    private static final Logger log = LoggerFactory.getLogger(
            ParentChildDashboardController.class
    );
    private final ParentChildDashboardService dashboardService;
    private final ParentScheduleCalendarService calendarService;
    private final ParentRecordService recordService;
    private final ParentNoticeService noticeService;

    public ParentChildDashboardController(
            ParentChildDashboardService dashboardService,
            ParentScheduleCalendarService calendarService,
            ParentRecordService recordService,
            ParentNoticeService noticeService
    ) {
        this.dashboardService = dashboardService;
        this.calendarService = calendarService;
        this.recordService = recordService;
        this.noticeService = noticeService;
    }

    @GetMapping({"/parent", "/parent/children"})
    String firstChildDashboard(
            @AuthenticationPrincipal SsamsPrincipal principal,
            HttpServletResponse response
    ) {
        SensitiveResponseHeaders.preventCaching(response);
        try {
            Long childId = dashboardService.findFirstChildId(principal.getUserId());
            return "redirect:/parent/children/" + childId;
        } catch (UnavailableParentAccountException exception) {
            throw new AccessDeniedException("Active parent account is required", exception);
        }
    }

    @GetMapping("/parent/children/{childId}")
    String childDashboard(
            @PathVariable Long childId,
            @RequestParam(name = "stroke", required = false) String rawStroke,
            @RequestParam(name = "distanceM", required = false) String rawDistance,
            @AuthenticationPrincipal SsamsPrincipal principal,
            Model model,
            HttpServletResponse response
    ) {
        SensitiveResponseHeaders.preventCaching(response);
        SwimStroke stroke = parseStroke(rawStroke);
        int distanceM = parseDistance(rawDistance);
        try {
            ParentRecordService.MainGraph mainGraph = recordService.findMainGraph(
                    principal.getUserId(), childId, stroke, distanceM
            );
            ParentChildDashboard dashboard = mainGraph.dashboard();
            String homePath = "/parent/children/" + childId;
            String homeSectionSuffix = homeSectionSuffix(stroke, distanceM);
            model.addAttribute("dashboard", dashboard);
            model.addAttribute("nextSchedule", calendarService.findNext(
                    principal.getUserId(), childId
            ));
            model.addAttribute("latestNotice", noticeService.findLatest(
                    principal.getUserId(), childId
            ).orElse(null));
            var entries = mainGraph.graph();
            var recordGraph = SwimRecordGraph.from(entries);
            model.addAttribute("recordGraph", recordGraph);
            if (!entries.isEmpty()) {
                model.addAttribute("latestRecord", recordGraph.points().getLast());
            }
            if (entries.size() > 1) {
                int difference = entries.getLast().elapsedMs() - entries.get(entries.size() - 2).elapsedMs();
                model.addAttribute("recordDifference", difference);
                model.addAttribute("recordDifferenceSeconds", SwimRecordTime.formatSeconds(Math.abs(difference)));
            }
            model.addAttribute("recordStroke", stroke);
            model.addAttribute("recordDistance", distanceM);
            model.addAttribute("recordStrokes", SwimStroke.values());
            model.addAttribute("recordDistances", SwimRecord.DISTANCES);
            model.addAttribute("parentHomeReturnTo", homePath + homeSectionSuffix);
            model.addAttribute("parentHomeSectionSuffix", homeSectionSuffix);
            model.addAttribute("parentRecordDetailPath", homePath + "/records?tab=main&stroke="
                    + stroke + "&distanceM=" + distanceM + "&page=0");
        } catch (UnavailableParentAccountException exception) {
            throw new AccessDeniedException("Active parent account is required", exception);
        }
        model.addAttribute("selectedChildId", childId);
        return "child/parent/dashboard";
    }

    @ExceptionHandler(ChildDashboardNotFoundException.class)
    String childDashboardNotFound(HttpServletResponse response) {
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

    private static int parseDistance(String rawDistance) {
        if (rawDistance == null) {
            return 50;
        }
        if (!rawDistance.matches("25|50|100|200")) {
            throw new InvalidQueryException();
        }
        return Integer.parseInt(rawDistance);
    }

    private static String homeSectionSuffix(SwimStroke stroke, int distanceM) {
        return "?stroke=" + stroke + "&distanceM=" + distanceM;
    }

    private static final class InvalidQueryException extends RuntimeException {
    }
}
