package com.ssams.account.web;

import com.ssams.account.application.AccountPasswordService;
import com.ssams.account.application.AccountPasswordService.ResetPassword;
import com.ssams.global.web.SensitiveResponseHeaders;
import com.ssams.global.i18n.LocalizedMessages;
import com.ssams.global.i18n.SupportedLanguage;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

@Controller
public class AdminPasswordController {
    private static final String[] RESULT_MESSAGES = {
            "password.reset.title", "password.reset.success", "settings.account.loginId",
            "password.reset.warning", "password.reset.label", "password.copy",
            "password.copy.success", "password.copy.failure", "child.management.backToDetail"
    };
    private final AccountPasswordService passwords;
    private final LocalizedMessages messages;

    public AdminPasswordController(AccountPasswordService passwords, LocalizedMessages messages) {
        this.passwords = passwords;
        this.messages = messages;
    }

    @PostMapping("/admin/parents/{parentId}/password/reset")
    String reset(@PathVariable long parentId, @RequestParam long returnChildId,
                 RedirectAttributes redirect, HttpServletResponse response) {
        SensitiveResponseHeaders.preventCaching(response);
        // Flash는 다음 결과 조회에서 한 번 소비되며 원문 비밀번호는 URL이나 DB에 남기지 않는다.
        redirect.addFlashAttribute("resetPassword", passwords.resetParentPassword(parentId, returnChildId));
        return "redirect:/admin/parents/" + parentId + "/password/reset-result";
    }

    @GetMapping("/admin/parents/{parentId}/password/reset-result")
    String result(@PathVariable long parentId, Model model, HttpServletResponse response) {
        SensitiveResponseHeaders.preventCaching(response);
        if (!(model.getAttribute("resetPassword") instanceof ResetPassword reset)
                || reset.parentId() != parentId) {
            return "redirect:/admin/children";
        }
        model.addAttribute("passwordReturnPath", "/admin/children/" + reset.childId());
        model.addAttribute("resetMessagesKo", messages.forLanguage(SupportedLanguage.KOREAN, RESULT_MESSAGES));
        model.addAttribute("resetMessagesEn", messages.forLanguage(SupportedLanguage.ENGLISH, RESULT_MESSAGES));
        return "account/password-reset";
    }
}
