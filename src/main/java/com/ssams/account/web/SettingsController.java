package com.ssams.account.web;

import com.ssams.account.application.AccountSettingsService;
import com.ssams.account.domain.UserRole;
import com.ssams.auth.security.SsamsPrincipal;
import com.ssams.child.application.ParentChildDashboardService;
import com.ssams.child.application.UnavailableParentAccountException;
import com.ssams.global.web.SensitiveResponseHeaders;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;

@Controller
public class SettingsController {

    private final AccountSettingsService settingsService;
    private final ParentChildDashboardService dashboardService;

    public SettingsController(AccountSettingsService settingsService, ParentChildDashboardService dashboardService) {
        this.settingsService = settingsService;
        this.dashboardService = dashboardService;
    }

    @GetMapping("/settings")
    String settings(@AuthenticationPrincipal SsamsPrincipal principal,
                    @RequestParam(required = false) Long childId,
                    Model model, HttpServletResponse response) {
        SensitiveResponseHeaders.preventCaching(response);
        var settings = settingsService.findSettings(principal.getUserId());
        model.addAttribute("settings", settings);
        model.addAttribute("settingsReturnTo", "/settings");
        if (settings.role() == UserRole.PARENT) {
            try {
                model.addAttribute("parentChildNames",
                        String.join(", ", dashboardService.findChildNames(principal.getUserId())));
                dashboardService.findSelectedChildId(principal.getUserId(), childId).ifPresent(selectedChildId -> {
                    model.addAttribute("parentHomePath", "/parent/children/" + selectedChildId);
                    model.addAttribute("settingsReturnTo", "/settings?childId=" + selectedChildId);
                });
            } catch (UnavailableParentAccountException exception) {
                throw new AccessDeniedException("Active parent account is required", exception);
            }
        }
        return "account/settings";
    }
}
