package com.ssams.child.web.parent;

import com.ssams.auth.security.SsamsPrincipal;
import com.ssams.child.application.ChildDashboardNotFoundException;
import com.ssams.child.application.ParentChildDashboardService;
import com.ssams.child.application.UnavailableParentAccountException;
import com.ssams.content.application.ParentNoticeService;
import com.ssams.global.web.SensitiveResponseHeaders;
import com.ssams.schedule.application.ParentScheduleCalendarService;
import com.ssams.swim.application.ParentRecordService;
import com.ssams.swim.web.SwimRecordGraph;
import com.ssams.swim.web.SwimRecordSummary;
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
            @AuthenticationPrincipal SsamsPrincipal principal,
            Model model,
            HttpServletResponse response
    ) {
        SensitiveResponseHeaders.preventCaching(response);
        try {
            var records = recordService.findHomeRecords(principal.getUserId(), childId);
            String homePath = "/parent/children/" + childId;
            model.addAttribute("dashboard", records.dashboard());
            model.addAttribute("nextSchedule", calendarService.findNext(
                    principal.getUserId(), childId
            ));
            model.addAttribute("latestNotice", noticeService.findLatest(
                    principal.getUserId(), childId
            ).orElse(null));
            model.addAttribute("recordGraph", SwimRecordGraph.from(records.graph()));
            var measurement = records.measurement();
            model.addAttribute("recordSummary", measurement == null ? null
                    : SwimRecordSummary.from(measurement.entry(), measurement.previous()));
            model.addAttribute("newPersonalBest", records.newPersonalBest());
            model.addAttribute("recordStroke", records.stroke());
            model.addAttribute("recordDistance", records.distanceM());
            model.addAttribute("parentHomePath", homePath);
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

    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    void badRequest(HttpServletResponse response) throws IOException {
        SensitiveResponseHeaders.preventCaching(response);
        response.sendError(HttpStatus.BAD_REQUEST.value());
    }
}
