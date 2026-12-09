package com.ssams.content.web.parent;

import com.ssams.auth.security.SsamsPrincipal;
import com.ssams.child.application.ChildDashboardNotFoundException;
import com.ssams.child.application.UnavailableParentAccountException;
import com.ssams.content.application.NoticeNotFoundException;
import com.ssams.content.application.NoticeValidationException;
import com.ssams.content.application.ParentNoticeService;
import com.ssams.global.web.SensitiveResponseHeaders;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpMethod;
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
public class ParentNoticeController {

    private static final Logger log = LoggerFactory.getLogger(ParentNoticeController.class);
    private static final String LIST_VIEW = "content/list";
    private static final String DETAIL_VIEW = "content/detail";

    private final ParentNoticeService noticeService;

    public ParentNoticeController(ParentNoticeService noticeService) {
        this.noticeService = noticeService;
    }

    @GetMapping("/parent/children/{childId}/notices")
    String notices(
            @PathVariable long childId,
            @RequestParam(name = "page", required = false) String rawPage,
            @AuthenticationPrincipal SsamsPrincipal principal,
            Model model,
            HttpServletResponse response
    ) {
        SensitiveResponseHeaders.preventCaching(response);
        int page = parsePage(rawPage);
        try {
            var result = noticeService.findPage(principal.getUserId(), childId, page);
            if (result.notices().isEmpty() && result.notices().getNumber() > 0) {
                return "redirect:/parent/children/" + childId + "/notices?page=0";
            }
            addNavigationModel(model, childId, page);
            model.addAttribute("dashboard", result.dashboard());
            model.addAttribute("selectedChildId", childId);
            model.addAttribute("noticePage", result.notices());
            if (result.notices().hasPrevious()) {
                model.addAttribute(
                        "noticePreviousPath",
                        noticeListPath(childId, page - 1)
                );
            }
            if (result.notices().hasNext()) {
                model.addAttribute(
                        "noticeNextPath",
                        noticeListPath(childId, page + 1)
                );
            }
            return LIST_VIEW;
        } catch (UnavailableParentAccountException exception) {
            throw new AccessDeniedException("Active parent account is required", exception);
        }
    }

    @GetMapping("/parent/children/{childId}/notices/{noticeId}")
    String detail(
            @PathVariable long childId,
            @PathVariable long noticeId,
            @AuthenticationPrincipal SsamsPrincipal principal,
            Model model,
            HttpServletRequest request,
            HttpServletResponse response
    ) {
        SensitiveResponseHeaders.preventCaching(response);
        try {
            var result = HttpMethod.GET.matches(request.getMethod())
                    ? noticeService.openDetail(principal.getUserId(), childId, noticeId)
                    : noticeService.findDetail(principal.getUserId(), childId, noticeId);
            addNavigationModel(model, childId, 0);
            model.addAttribute("dashboard", result.dashboard());
            model.addAttribute("selectedChildId", childId);
            model.addAttribute("notice", result.notice());
            return DETAIL_VIEW;
        } catch (UnavailableParentAccountException exception) {
            throw new AccessDeniedException("Active parent account is required", exception);
        }
    }

    @ExceptionHandler({
            ChildDashboardNotFoundException.class,
            NoticeNotFoundException.class
    })
    String notFound(HttpServletResponse response) {
        SensitiveResponseHeaders.preventCaching(response);
        response.setStatus(HttpStatus.NOT_FOUND.value());
        log.warn("security_event=parent_notice_not_found");
        return "child/parent/not-found";
    }

    @ExceptionHandler({
            NoticeValidationException.class,
            MethodArgumentTypeMismatchException.class
    })
    void badRequest(HttpServletResponse response) throws IOException {
        SensitiveResponseHeaders.preventCaching(response);
        response.sendError(HttpStatus.BAD_REQUEST.value());
    }

    private static void addNavigationModel(Model model, long childId, int page) {
        String homePath = "/parent/children/" + childId;
        model.addAttribute("parentHomePath", homePath);
        model.addAttribute("noticeListPath", homePath + "/notices");
        model.addAttribute("noticeReturnTo", noticeListPath(childId, page));
        model.addAttribute("noticeActiveNav", "parent-notices");
        model.addAttribute("parentNoticeSectionSuffix", "/notices?page=0");
    }

    private static String noticeListPath(long childId, int page) {
        return "/parent/children/" + childId + "/notices?page=" + page;
    }

    private static int parsePage(String rawPage) {
        if (rawPage == null) {
            return 0;
        }
        if (!rawPage.matches("0|[1-9][0-9]{0,9}")) {
            throw new NoticeValidationException(
                    NoticeValidationException.Reason.INVALID_PAGE
            );
        }
        try {
            return Integer.parseInt(rawPage);
        } catch (NumberFormatException exception) {
            throw new NoticeValidationException(
                    NoticeValidationException.Reason.INVALID_PAGE
            );
        }
    }
}
