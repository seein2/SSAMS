package com.ssams.account.web;

import com.ssams.account.application.AccountSettingsService;
import com.ssams.auth.security.SsamsPrincipal;
import com.ssams.global.web.SensitiveResponseHeaders;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;

@Controller
public class SettingsController {

    private final AccountSettingsService settingsService;

    public SettingsController(AccountSettingsService settingsService) {
        this.settingsService = settingsService;
    }

    @GetMapping("/settings")
    String settings(@AuthenticationPrincipal SsamsPrincipal principal,
                    Model model, HttpServletResponse response) {
        SensitiveResponseHeaders.preventCaching(response);
        model.addAttribute("settings", settingsService.findSettings(principal.getUserId()));
        return "account/settings";
    }
}
