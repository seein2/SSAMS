package com.ssams.child.web.parent;

import com.ssams.auth.security.SsamsPrincipal;
import com.ssams.child.application.ChildDashboardNotFoundException;
import com.ssams.child.application.ParentChildDashboard;
import com.ssams.child.application.ParentChildDashboardService;
import com.ssams.child.application.UnavailableParentAccountException;
import com.ssams.global.web.SensitiveResponseHeaders;
import com.ssams.schedule.application.ParentScheduleCalendarService;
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

@Controller
public class ParentChildDashboardController {

    private static final Logger log = LoggerFactory.getLogger(
            ParentChildDashboardController.class
    );
    private final ParentChildDashboardService dashboardService;
    private final ParentScheduleCalendarService calendarService;

    public ParentChildDashboardController(
            ParentChildDashboardService dashboardService,
            ParentScheduleCalendarService calendarService
    ) {
        this.dashboardService = dashboardService;
        this.calendarService = calendarService;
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
            ParentChildDashboard dashboard = dashboardService.findDashboard(
                    principal.getUserId(),
                    childId
            );
            model.addAttribute("dashboard", dashboard);
            model.addAttribute("nextSchedule", calendarService.findNext(
                    principal.getUserId(), childId
            ));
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
}
