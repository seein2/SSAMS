package com.ssams.account.web;

import com.ssams.account.application.InvalidInvitationTargetException;
import com.ssams.account.application.IssuedInvitation;
import com.ssams.account.application.ParentInvitationService;
import com.ssams.global.i18n.LocalizedMessages;
import com.ssams.global.i18n.SupportedLanguage;
import com.ssams.global.web.SensitiveResponseHeaders;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

import java.util.Locale;

@Controller
@RequestMapping("/admin/parents/{parentId}/invitations")
public class AdminInvitationController {

    private static final String GENERIC_MANAGEMENT_ERROR = "invitation.management.error";
    private static final String REVOCATION_SUCCESS = "invitation.revoke.success";
    private static final String[] ISSUED_VIEW_MESSAGE_KEYS = {
            "invitation.issued.title",
            "invitation.issued.eyebrow",
            "invitation.issued.heading",
            "invitation.issued.warning",
            "invitation.code",
            "invitation.issued.expiresAt",
            "invitation.issued.notice",
            "common.backToAdmin"
    };

    private final ParentInvitationService parentInvitationService;
    private final LocalizedMessages localizedMessages;

    public AdminInvitationController(
            ParentInvitationService parentInvitationService,
            LocalizedMessages localizedMessages
    ) {
        this.parentInvitationService = parentInvitationService;
        this.localizedMessages = localizedMessages;
    }

    @PostMapping("/reissue")
    String reissueInvitation(
            @PathVariable long parentId,
            Model model,
            RedirectAttributes redirectAttributes,
            HttpServletResponse response,
            Locale locale
    ) {
        try {
            IssuedInvitation issuedInvitation = parentInvitationService.reissueInvitation(parentId);
            SensitiveResponseHeaders.preventCaching(response);
            model.addAttribute("issuedInvitation", issuedInvitation);
            addInPlaceMessages(model, ISSUED_VIEW_MESSAGE_KEYS);
            return "account/invitation/issued";
        } catch (InvalidInvitationTargetException exception) {
            redirectAttributes.addFlashAttribute(
                    "invitationError",
                    message(GENERIC_MANAGEMENT_ERROR, locale)
            );
            return "redirect:/admin";
        }
    }

    @PostMapping("/revoke")
    String revokeInvitations(
            @PathVariable long parentId,
            RedirectAttributes redirectAttributes,
            Locale locale
    ) {
        try {
            parentInvitationService.revokeInvitations(parentId);
            redirectAttributes.addFlashAttribute(
                    "invitationSuccess",
                    message(REVOCATION_SUCCESS, locale)
            );
        } catch (InvalidInvitationTargetException exception) {
            redirectAttributes.addFlashAttribute(
                    "invitationError",
                    message(GENERIC_MANAGEMENT_ERROR, locale)
            );
        }
        return "redirect:/admin";
    }

    private String message(String code, Locale locale) {
        return localizedMessages.get(code, locale);
    }

    private void addInPlaceMessages(Model model, String... keys) {
        model.addAttribute(
                "inPlaceMessagesKo",
                localizedMessages.forLanguage(SupportedLanguage.KOREAN, keys)
        );
        model.addAttribute(
                "inPlaceMessagesEn",
                localizedMessages.forLanguage(SupportedLanguage.ENGLISH, keys)
        );
    }
}
