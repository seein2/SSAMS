package com.ssams.content.web.coach;

import com.ssams.account.application.AccountSettingsService;
import com.ssams.account.domain.UserRole;
import com.ssams.auth.security.SsamsPrincipal;
import com.ssams.content.application.AdminNoticeService;
import com.ssams.content.application.NoticeNotFoundException;
import com.ssams.content.application.NoticeValidationException;
import com.ssams.global.web.SensitiveResponseHeaders;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

import java.io.IOException;

@Controller
@RequestMapping("/coach/notices")
public class CoachNoticeController {

    private final AdminNoticeService noticeService;
    private final AccountSettingsService accountSettingsService;

    public CoachNoticeController(
            AdminNoticeService noticeService,
            AccountSettingsService accountSettingsService
    ) {
        this.noticeService = noticeService;
        this.accountSettingsService = accountSettingsService;
    }

    @GetMapping
    String notices(
            @RequestParam(name = "page", required = false) String rawPage,
            @AuthenticationPrincipal SsamsPrincipal principal,
            Model model,
            HttpServletResponse response
    ) {
        SensitiveResponseHeaders.preventCaching(response);
        requireActiveStaff(principal);
        int page = parsePage(rawPage);
        var noticePage = noticeService.findAll(page);
        if (noticePage.isEmpty() && noticePage.getNumber() > 0) {
            return "redirect:/coach/notices?page=0";
        }
        addNavigationModel(model, "/coach/notices?page=" + page);
        model.addAttribute("noticePage", noticePage);
        if (noticePage.hasPrevious()) {
            model.addAttribute("noticePreviousPath", "/coach/notices?page=" + (page - 1));
        }
        if (noticePage.hasNext()) {
            model.addAttribute("noticeNextPath", "/coach/notices?page=" + (page + 1));
        }
        return "content/list";
    }

    @GetMapping("/{noticeId}")
    String detail(
            @PathVariable long noticeId,
            @AuthenticationPrincipal SsamsPrincipal principal,
            Model model,
            HttpServletResponse response
    ) {
        SensitiveResponseHeaders.preventCaching(response);
        requireActiveStaff(principal);
        model.addAttribute("notice", noticeService.find(noticeId));
        addNavigationModel(model, "/coach/notices/" + noticeId);
        return "content/detail";
    }

    @ExceptionHandler(NoticeNotFoundException.class)
    void notFound(HttpServletResponse response) throws IOException {
        SensitiveResponseHeaders.preventCaching(response);
        response.sendError(HttpStatus.NOT_FOUND.value());
    }

    @ExceptionHandler({NoticeValidationException.class, MethodArgumentTypeMismatchException.class})
    void badRequest(HttpServletResponse response) throws IOException {
        SensitiveResponseHeaders.preventCaching(response);
        response.sendError(HttpStatus.BAD_REQUEST.value());
    }

    private void requireActiveStaff(SsamsPrincipal principal) {
        UserRole role = principal == null ? null
                : accountSettingsService.findSettings(principal.getUserId()).role();
        if (role != UserRole.ADMIN && role != UserRole.COACH) {
            throw new AccessDeniedException("Active staff account is required");
        }
    }

    private static void addNavigationModel(Model model, String returnTo) {
        model.addAttribute("noticeListPath", "/coach/notices");
        model.addAttribute("noticeReturnTo", returnTo);
        model.addAttribute("noticeActiveNav", "coach-notices");
    }

    private static int parsePage(String rawPage) {
        if (rawPage == null) {
            return 0;
        }
        if (!rawPage.matches("0|[1-9][0-9]{0,9}")) {
            throw new NoticeValidationException(NoticeValidationException.Reason.INVALID_PAGE);
        }
        try {
            return Integer.parseInt(rawPage);
        } catch (NumberFormatException exception) {
            throw new NoticeValidationException(NoticeValidationException.Reason.INVALID_PAGE);
        }
    }
}
