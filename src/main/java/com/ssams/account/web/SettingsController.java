package com.ssams.account.web;

import com.ssams.account.application.AccountPasswordService;
import com.ssams.account.application.AccountSettingsService;
import com.ssams.account.domain.UserRole;
import com.ssams.auth.security.SsamsPrincipal;
import com.ssams.child.application.ParentChildDashboardService;
import com.ssams.child.application.UnavailableParentAccountException;
import com.ssams.global.i18n.LocalizedMessages;
import com.ssams.global.web.SensitiveResponseHeaders;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.web.authentication.logout.CookieClearingLogoutHandler;
import org.springframework.security.web.authentication.logout.SecurityContextLogoutHandler;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.validation.BindingResult;
import org.springframework.validation.BeanPropertyBindingResult;
import org.springframework.validation.FieldError;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;

import java.util.Locale;

@Controller
public class SettingsController {

    private final AccountSettingsService settingsService;
    private final ParentChildDashboardService dashboardService;
    private final AccountPasswordService passwords;
    private final LocalizedMessages messages;

    public SettingsController(AccountSettingsService settingsService, ParentChildDashboardService dashboardService,
                              AccountPasswordService passwords, LocalizedMessages messages) {
        this.settingsService = settingsService;
        this.dashboardService = dashboardService;
        this.passwords = passwords;
        this.messages = messages;
    }

    @GetMapping("/settings")
    String settings(@AuthenticationPrincipal SsamsPrincipal principal,
                    @RequestParam(required = false) Long childId,
                    Model model, HttpServletResponse response) {
        prepareSettings(principal, childId, model, response);
        return "account/settings";
    }

    private void prepareSettings(SsamsPrincipal principal, Long childId, Model model, HttpServletResponse response) {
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
    }

    @GetMapping("/settings/password")
    String passwordPage(@AuthenticationPrincipal SsamsPrincipal principal,
                        @RequestParam(required = false) Long childId,
                        Model model, HttpServletResponse response) {
        model.addAttribute("passwordChangeForm", new PasswordChangeForm());
        return preparePasswordPage(principal, childId, model, response);
    }

    @PostMapping("/settings/password")
    String changePassword(@AuthenticationPrincipal SsamsPrincipal principal,
                          @RequestParam(required = false) Long childId,
                          @Valid @ModelAttribute PasswordChangeForm passwordChangeForm,
                          BindingResult errors, Model model, HttpServletRequest request,
                          HttpServletResponse response, Authentication authentication, Locale locale) {
        SensitiveResponseHeaders.preventCaching(response);
        if (!errors.hasErrors()) {
            try {
                passwords.changePassword(principal.getUserId(),
                        passwordChangeForm.getCurrentPassword(), passwordChangeForm.getNewPassword());
                passwordChangeForm.clearSensitiveFields();
                new SecurityContextLogoutHandler().logout(request, response, authentication);
                new CookieClearingLogoutHandler("JSESSIONID").logout(request, response, authentication);
                return "redirect:/login?passwordChanged";
            } catch (AccountPasswordService.PasswordChangeRejected exception) {
                errors.rejectValue(exception.field(), exception.code(), messages.get(exception.code(), locale));
            }
        }
        passwordChangeForm.clearSensitiveFields();
        var sanitized = new BeanPropertyBindingResult(passwordChangeForm, "passwordChangeForm");
        for (var error : errors.getAllErrors()) {
            sanitized.addError(error instanceof FieldError fieldError
                    ? new FieldError("passwordChangeForm", fieldError.getField(), null,
                            fieldError.isBindingFailure(), fieldError.getCodes(),
                            fieldError.getArguments(), fieldError.getDefaultMessage())
                    : error);
        }
        model.addAttribute(BindingResult.MODEL_KEY_PREFIX + "passwordChangeForm", sanitized);
        return preparePasswordPage(principal, childId, model, response);
    }

    private String preparePasswordPage(SsamsPrincipal principal, Long childId, Model model,
                                       HttpServletResponse response) {
        prepareSettings(principal, childId, model, response);
        String settingsPath = (String) model.getAttribute("settingsReturnTo");
        model.addAttribute("passwordBackPath", settingsPath);
        model.addAttribute("passwordPath", settingsPath.replace("/settings", "/settings/password"));
        return "account/password";
    }
}
