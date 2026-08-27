package com.ssams.child.web.parent;

import com.ssams.auth.security.SsamsPrincipal;
import com.ssams.child.application.ChildDashboardNotFoundException;
import com.ssams.child.application.ParentChildDashboard;
import com.ssams.child.application.ParentChildDashboardService;
import com.ssams.child.application.UnavailableParentAccountException;
import com.ssams.child.domain.SwimLevel;
import com.ssams.global.web.SensitiveResponseHeaders;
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

import java.util.Map;

@Controller
public class ParentChildDashboardController {

    private static final Logger log = LoggerFactory.getLogger(
            ParentChildDashboardController.class
    );
    private static final Map<SwimLevel, String> SWIM_LEVEL_LABELS = Map.of(
            SwimLevel.UNASSESSED, "미정",
            SwimLevel.WHITE, "WHITE",
            SwimLevel.YELLOW, "YELLOW",
            SwimLevel.BLUE, "BLUE",
            SwimLevel.RED, "RED",
            SwimLevel.BLACK, "BLACK"
    );

    private final ParentChildDashboardService dashboardService;

    public ParentChildDashboardController(ParentChildDashboardService dashboardService) {
        this.dashboardService = dashboardService;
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
        } catch (UnavailableParentAccountException exception) {
            throw new AccessDeniedException("Active parent account is required", exception);
        }
        model.addAttribute("selectedChildId", childId);
        model.addAttribute("swimLevelLabels", SWIM_LEVEL_LABELS);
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
