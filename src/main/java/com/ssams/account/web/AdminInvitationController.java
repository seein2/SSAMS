package com.ssams.account.web;

import com.ssams.account.application.InvalidInvitationTargetException;
import com.ssams.account.application.IssuedInvitation;
import com.ssams.account.application.ParentInvitationService;
import com.ssams.global.web.SensitiveResponseHeaders;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

@Controller
@RequestMapping("/admin/parents/{parentId}/invitations")
public class AdminInvitationController {

    private static final String GENERIC_MANAGEMENT_ERROR =
            "초대를 처리할 수 없습니다. 대상 계정의 상태를 확인해 주세요.";

    private final ParentInvitationService parentInvitationService;

    public AdminInvitationController(ParentInvitationService parentInvitationService) {
        this.parentInvitationService = parentInvitationService;
    }

    @PostMapping("/reissue")
    String reissueInvitation(
            @PathVariable long parentId,
            Model model,
            RedirectAttributes redirectAttributes,
            HttpServletResponse response
    ) {
        try {
            IssuedInvitation issuedInvitation = parentInvitationService.reissueInvitation(parentId);
            SensitiveResponseHeaders.preventCaching(response);
            model.addAttribute("issuedInvitation", issuedInvitation);
            return "account/invitation/issued";
        } catch (InvalidInvitationTargetException exception) {
            redirectAttributes.addFlashAttribute("invitationError", GENERIC_MANAGEMENT_ERROR);
            return "redirect:/admin";
        }
    }

    @PostMapping("/revoke")
    String revokeInvitations(
            @PathVariable long parentId,
            RedirectAttributes redirectAttributes
    ) {
        try {
            parentInvitationService.revokeInvitations(parentId);
            redirectAttributes.addFlashAttribute("invitationSuccess", "초대를 취소했습니다.");
        } catch (InvalidInvitationTargetException exception) {
            redirectAttributes.addFlashAttribute("invitationError", GENERIC_MANAGEMENT_ERROR);
        }
        return "redirect:/admin";
    }
}
