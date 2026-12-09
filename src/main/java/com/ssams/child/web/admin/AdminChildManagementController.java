package com.ssams.child.web.admin;

import com.ssams.child.application.ChildManagementNotFoundException;
import com.ssams.child.application.ChildManagementService;
import com.ssams.child.application.InvalidChildUpdateException;
import com.ssams.child.domain.ChildStatus;
import com.ssams.child.domain.SwimLevel;
import com.ssams.global.i18n.LocalizedMessages;
import com.ssams.global.web.SensitiveResponseHeaders;
import com.ssams.schedule.application.ChildLessonQueryService;
import com.ssams.swim.application.SwimRecordGraphService;
import com.ssams.swim.application.SwimRecordValidationException;
import com.ssams.swim.domain.SwimRecord;
import com.ssams.swim.domain.SwimStroke;
import com.ssams.swim.web.SwimRecordGraph;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.validation.BindingResult;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

import java.io.IOException;
import java.util.Locale;

@Controller
@RequestMapping("/admin/children")
public class AdminChildManagementController {

    private static final String EDIT_FORM_ATTRIBUTE = "childEditForm";
    private static final String LESSON_ASSIGNMENT_FORM_ATTRIBUTE =
            "childLessonAssignmentForm";
    private static final String LIST_VIEW = "child/admin/list";
    private static final String DETAIL_VIEW = "child/admin/detail";
    private static final String EDIT_VIEW = "child/admin/edit";

    private final ChildManagementService childManagementService;
    private final ChildLessonQueryService childLessonQueryService;
    private final SwimRecordGraphService recordGraphs;
    private final LocalizedMessages messages;

    public AdminChildManagementController(
            ChildManagementService childManagementService,
            ChildLessonQueryService childLessonQueryService,
            SwimRecordGraphService recordGraphs,
            LocalizedMessages messages
    ) {
        this.childManagementService = childManagementService;
        this.childLessonQueryService = childLessonQueryService;
        this.recordGraphs = recordGraphs;
        this.messages = messages;
    }

    @GetMapping
    String children(
            @RequestParam(required = false) String name,
            @RequestParam(required = false) ChildStatus status,
            Model model,
            HttpServletResponse response
    ) {
        SensitiveResponseHeaders.preventCaching(response);
        String normalizedName = name == null ? "" : name.strip();
        model.addAttribute("children", childManagementService.findAll(normalizedName, status));
        model.addAttribute("childNameQuery", normalizedName);
        model.addAttribute("selectedChildStatus", status);
        model.addAttribute("childStatuses", ChildStatus.values());
        model.addAttribute("searchActive", !normalizedName.isEmpty() || status != null);
        return LIST_VIEW;
    }

    @GetMapping("/{childId}")
    String childDetail(
            @PathVariable long childId,
            @RequestParam(defaultValue = "FREESTYLE") SwimStroke stroke,
            @RequestParam(defaultValue = "50") int distanceM,
            Model model,
            HttpServletResponse response
    ) {
        SensitiveResponseHeaders.preventCaching(response);
        model.addAttribute("child", childManagementService.find(childId));
        var recentRecords = recordGraphs.findRecent(childId, stroke, distanceM);
        model.addAttribute("recentRecords", recentRecords);
        model.addAttribute("recordGraph", SwimRecordGraph.from(recentRecords.entries()));
        model.addAttribute("recordStroke", stroke);
        model.addAttribute("recordDistance", distanceM);
        model.addAttribute("recordStrokes", SwimStroke.values());
        model.addAttribute("recordDistances", SwimRecord.DISTANCES);
        model.addAttribute(
                "lessonManagement",
                childLessonQueryService.findLessonManagement(childId)
        );
        if (!model.containsAttribute(LESSON_ASSIGNMENT_FORM_ATTRIBUTE)) {
            model.addAttribute(
                    LESSON_ASSIGNMENT_FORM_ATTRIBUTE,
                    new ChildLessonAssignmentForm()
            );
        }
        model.addAttribute("childLanguageReturnTo", "/admin/children/" + childId);
        return DETAIL_VIEW;
    }

    @GetMapping("/{childId}/edit")
    String editChild(
            @PathVariable long childId,
            Model model,
            HttpServletResponse response
    ) {
        SensitiveResponseHeaders.preventCaching(response);
        var child = childManagementService.find(childId);
        if (!model.containsAttribute(EDIT_FORM_ATTRIBUTE)) {
            model.addAttribute(EDIT_FORM_ATTRIBUTE, ChildEditForm.from(child));
        }
        addEditModel(model, child);
        model.addAttribute(
                "childLanguageReturnTo",
                "/admin/children/" + childId + "/edit"
        );
        return EDIT_VIEW;
    }

    @PostMapping("/{childId}")
    String updateChild(
            @PathVariable long childId,
            @Valid @ModelAttribute(EDIT_FORM_ATTRIBUTE) ChildEditForm form,
            BindingResult bindingResult,
            Model model,
            RedirectAttributes redirectAttributes,
            HttpServletResponse response,
            Locale locale
    ) {
        SensitiveResponseHeaders.preventCaching(response);
        var child = childManagementService.find(childId);
        if (bindingResult.hasErrors()) {
            addEditModel(model, child);
            model.addAttribute(
                    "childLanguageReturnTo",
                    "/admin/children/" + childId + "/edit"
            );
            return EDIT_VIEW;
        }

        try {
            childManagementService.update(childId, form.toCommand());
            redirectAttributes.addFlashAttribute(
                    "childManagementSuccess",
                    messages.get("child.management.update.success", locale)
            );
            return detailRedirect(childId);
        } catch (InvalidChildUpdateException exception) {
            bindingResult.reject(
                    "child.update.invalid",
                    messages.get("child.management.update.invalid", locale)
            );
            addEditModel(model, childManagementService.find(childId));
            model.addAttribute(
                    "childLanguageReturnTo",
                    "/admin/children/" + childId + "/edit"
            );
            return EDIT_VIEW;
        }
    }

    @ExceptionHandler(ChildManagementNotFoundException.class)
    String childNotFound(HttpServletResponse response) {
        SensitiveResponseHeaders.preventCaching(response);
        response.setStatus(HttpStatus.NOT_FOUND.value());
        return "error/404";
    }

    @ExceptionHandler({SwimRecordValidationException.class, MethodArgumentTypeMismatchException.class})
    void badRequest(HttpServletResponse response) throws IOException {
        SensitiveResponseHeaders.preventCaching(response);
        response.sendError(HttpStatus.BAD_REQUEST.value());
    }

    private static void addEditModel(
            Model model,
            ChildManagementService.ChildProfile child
    ) {
        model.addAttribute("child", child);
        model.addAttribute("childStatuses", ChildStatus.values());
        model.addAttribute("swimLevels", SwimLevel.values());
    }

    private static String detailRedirect(long childId) {
        return "redirect:/admin/children/" + childId;
    }
}
