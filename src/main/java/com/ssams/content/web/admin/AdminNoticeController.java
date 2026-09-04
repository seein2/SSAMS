package com.ssams.content.web.admin;

import com.ssams.auth.security.SsamsPrincipal;
import com.ssams.content.application.AdminNoticeService;
import com.ssams.content.application.AdminNoticeService.AdminDetail;
import com.ssams.content.application.AdminNoticeService.TargetOption;
import com.ssams.content.application.NoticeNotFoundException;
import com.ssams.content.application.NoticeValidationException;
import com.ssams.content.domain.Notice;
import com.ssams.global.i18n.LocalizedMessages;
import com.ssams.global.web.SensitiveResponseHeaders;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.PositiveOrZero;
import org.springframework.beans.InvalidPropertyException;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.validation.BindingResult;
import org.springframework.web.bind.WebDataBinder;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.InitBinder;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

import java.io.IOException;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Collectors;

import static com.ssams.content.application.NoticeValidationException.Reason.EXPANSION_CONFIRMATION_REQUIRED;
import static com.ssams.content.application.NoticeValidationException.Reason.STALE_NOTICE;

@Controller
@RequestMapping("/admin/notices")
public class AdminNoticeController {

    private static final String FORM_ATTRIBUTE = "noticeForm";
    private static final String LIST_VIEW = "content/admin/list";
    private static final String CREATE_VIEW = "content/admin/new";
    private static final String DETAIL_VIEW = "content/admin/detail";
    private static final String EDIT_VIEW = "content/admin/edit";
    private static final String STALE_VIEW = "content/admin/stale";

    private final AdminNoticeService noticeService;
    private final LocalizedMessages messages;

    public AdminNoticeController(
            AdminNoticeService noticeService,
            LocalizedMessages messages
    ) {
        this.noticeService = noticeService;
        this.messages = messages;
    }

    @InitBinder(FORM_ATTRIBUTE)
    void bindNoticeFields(WebDataBinder binder) {
        binder.setAllowedFields(
                "title",
                "body",
                "audience",
                "selectedChildIds",
                "expectedVersion",
                "expansionConfirmed"
        );
    }

    @GetMapping
    String notices(
            @RequestParam(name = "page", required = false) String rawPage,
            Model model,
            HttpServletResponse response
    ) {
        SensitiveResponseHeaders.preventCaching(response);
        int page = parsePage(rawPage);
        var noticePage = noticeService.findAll(page);
        if (noticePage.isEmpty() && noticePage.getNumber() > 0) {
            return "redirect:/admin/notices?page=0";
        }
        model.addAttribute("noticePage", noticePage);
        model.addAttribute("noticeReturnTo", "/admin/notices?page=" + page);
        if (noticePage.hasPrevious()) {
            model.addAttribute("noticePreviousPath", "/admin/notices?page=" + (page - 1));
        }
        if (noticePage.hasNext()) {
            model.addAttribute("noticeNextPath", "/admin/notices?page=" + (page + 1));
        }
        return LIST_VIEW;
    }

    @GetMapping("/new")
    String newNotice(Model model, HttpServletResponse response) {
        SensitiveResponseHeaders.preventCaching(response);
        if (!model.containsAttribute(FORM_ATTRIBUTE)) {
            NoticeForm form = new NoticeForm();
            form.setAudience(Notice.Audience.ALL);
            model.addAttribute(FORM_ATTRIBUTE, form);
        }
        addFormModel(model, null);
        return CREATE_VIEW;
    }

    @PostMapping
    String create(
            @AuthenticationPrincipal SsamsPrincipal principal,
            @Valid @ModelAttribute(FORM_ATTRIBUTE) NoticeForm form,
            BindingResult bindingResult,
            Model model,
            HttpServletResponse response,
            RedirectAttributes redirectAttributes,
            Locale locale
    ) {
        SensitiveResponseHeaders.preventCaching(response);
        if (bindingResult.hasErrors()) {
            addFormModel(model, null);
            return CREATE_VIEW;
        }
        try {
            long noticeId = noticeService.create(principal.getUserId(), form.toCommand());
            redirectAttributes.addFlashAttribute(
                    "noticeSuccess",
                    messages.get("notice.create.success", locale)
            );
            return detailRedirect(noticeId);
        } catch (NoticeValidationException exception) {
            reject(bindingResult, exception);
            addFormModel(model, null);
            return CREATE_VIEW;
        }
    }

    @GetMapping("/{noticeId}")
    String detail(
            @PathVariable long noticeId,
            Model model,
            HttpServletResponse response
    ) {
        SensitiveResponseHeaders.preventCaching(response);
        model.addAttribute("notice", noticeService.find(noticeId));
        return DETAIL_VIEW;
    }

    @GetMapping("/{noticeId}/edit")
    String edit(
            @PathVariable long noticeId,
            Model model,
            HttpServletResponse response
    ) {
        SensitiveResponseHeaders.preventCaching(response);
        AdminDetail notice = noticeService.find(noticeId);
        if (!model.containsAttribute(FORM_ATTRIBUTE)) {
            model.addAttribute(FORM_ATTRIBUTE, NoticeForm.from(notice));
        }
        addFormModel(model, notice);
        return EDIT_VIEW;
    }

    @PostMapping("/{noticeId}")
    String update(
            @PathVariable long noticeId,
            @AuthenticationPrincipal SsamsPrincipal principal,
            @Valid @ModelAttribute(FORM_ATTRIBUTE) NoticeForm form,
            BindingResult bindingResult,
            Model model,
            HttpServletResponse response,
            RedirectAttributes redirectAttributes,
            Locale locale
    ) {
        SensitiveResponseHeaders.preventCaching(response);
        AdminDetail notice = noticeService.find(noticeId);
        if (form.getExpectedVersion() == null && !bindingResult.hasFieldErrors("expectedVersion")) {
            bindingResult.rejectValue(
                    "expectedVersion",
                    "validation.notice.version.invalid"
            );
        }
        if (bindingResult.hasErrors()) {
            addFormModel(model, notice);
            return EDIT_VIEW;
        }
        try {
            noticeService.update(
                    principal.getUserId(),
                    noticeId,
                    form.getExpectedVersion(),
                    form.toCommand()
            );
            redirectAttributes.addFlashAttribute(
                    "noticeSuccess",
                    messages.get("notice.update.success", locale)
            );
            return detailRedirect(noticeId);
        } catch (NoticeValidationException exception) {
            if (exception.getReason() == STALE_NOTICE) {
                return stale(model, response, noticeId, false);
            }
            reject(bindingResult, exception);
            addFormModel(model, noticeService.find(noticeId));
            return EDIT_VIEW;
        }
    }

    @PostMapping("/{noticeId}/delete")
    String delete(
            @PathVariable long noticeId,
            @AuthenticationPrincipal SsamsPrincipal principal,
            @Valid @ModelAttribute("noticeDeleteForm") DeleteForm form,
            BindingResult bindingResult,
            Model model,
            HttpServletResponse response,
            RedirectAttributes redirectAttributes,
            Locale locale
    ) throws IOException {
        SensitiveResponseHeaders.preventCaching(response);
        if (bindingResult.hasErrors() || form.getExpectedVersion() == null) {
            response.sendError(HttpStatus.BAD_REQUEST.value());
            return null;
        }
        try {
            noticeService.delete(
                    principal.getUserId(),
                    noticeId,
                    form.getExpectedVersion()
            );
            redirectAttributes.addFlashAttribute(
                    "noticeSuccess",
                    messages.get("notice.delete.success", locale)
            );
            return "redirect:/admin/notices";
        } catch (NoticeValidationException exception) {
            if (exception.getReason() == STALE_NOTICE) {
                return stale(model, response, noticeId, true);
            }
            throw exception;
        }
    }

    @ExceptionHandler(NoticeNotFoundException.class)
    String notFound(HttpServletResponse response) {
        SensitiveResponseHeaders.preventCaching(response);
        response.setStatus(HttpStatus.NOT_FOUND.value());
        return "error/404";
    }

    @ExceptionHandler({
            NoticeValidationException.class,
            MethodArgumentTypeMismatchException.class,
            InvalidPropertyException.class
    })
    void badRequest(HttpServletResponse response) throws IOException {
        SensitiveResponseHeaders.preventCaching(response);
        response.sendError(HttpStatus.BAD_REQUEST.value());
    }

    private void addFormModel(Model model, AdminDetail notice) {
        List<TargetOption> activeTargetOptions = noticeService.findActiveTargetOptions();
        Set<Long> activeTargetIds = activeTargetOptions.stream()
                .map(TargetOption::childId)
                .collect(Collectors.toUnmodifiableSet());
        model.addAttribute("audiences", Arrays.asList(Notice.Audience.values()));
        model.addAttribute("activeTargetOptions", activeTargetOptions);
        model.addAttribute("inactiveSelectedTargets", notice == null
                ? List.of()
                : notice.selectedTargets().stream()
                .filter(target -> !activeTargetIds.contains(target.childId()))
                .toList());
        model.addAttribute(
                "activeSelectedTargetCount",
                activeSelectedTargetCount(model, activeTargetOptions)
        );
        model.addAttribute("notice", notice);
        model.addAttribute("noticeOriginalAudience", notice == null ? "" : notice.audience());
        model.addAttribute("noticeOriginalTargetIds", notice == null
                ? ""
                : notice.selectedTargets().stream()
                .map(target -> Long.toString(target.childId()))
                .collect(Collectors.joining(",")));
    }

    private static long activeSelectedTargetCount(
            Model model,
            List<TargetOption> activeTargetOptions
    ) {
        Object attribute = model.getAttribute(FORM_ATTRIBUTE);
        if (!(attribute instanceof NoticeForm form)) {
            return 0;
        }
        Set<Long> activeIds = activeTargetOptions.stream()
                .map(TargetOption::childId)
                .collect(Collectors.toUnmodifiableSet());
        return form.getSelectedChildIds().stream()
                .distinct()
                .filter(activeIds::contains)
                .count();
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

    private static void reject(
            BindingResult bindingResult,
            NoticeValidationException exception
    ) {
        String code = switch (exception.getReason()) {
            case INVALID_TARGETS -> "validation.notice.targets.invalid";
            case EXPANSION_CONFIRMATION_REQUIRED ->
                    "validation.notice.expansionConfirmation.required";
            default -> "validation.notice.invalid";
        };
        bindingResult.reject(code);
    }

    private static String stale(
            Model model,
            HttpServletResponse response,
            long noticeId,
            boolean delete
    ) {
        response.setStatus(HttpStatus.CONFLICT.value());
        model.addAttribute("noticeId", noticeId);
        model.addAttribute("noticeConflictDelete", delete);
        return STALE_VIEW;
    }

    private static String detailRedirect(long noticeId) {
        return "redirect:/admin/notices/" + noticeId;
    }

    public static final class DeleteForm {

        @PositiveOrZero(message = "{validation.notice.version.invalid}")
        private Long expectedVersion;

        public Long getExpectedVersion() {
            return expectedVersion;
        }

        public void setExpectedVersion(Long expectedVersion) {
            this.expectedVersion = expectedVersion;
        }
    }
}
