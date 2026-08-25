package com.ssams.member.controller;

import com.ssams.member.dto.InvitationCompletionForm;
import com.ssams.member.service.InvalidInvitationInputException;
import com.ssams.member.service.InvalidInvitationException;
import com.ssams.member.service.LoginIdUnavailableException;
import com.ssams.member.service.ParentInvitationService;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.validation.BeanPropertyBindingResult;
import org.springframework.validation.BindingResult;
import org.springframework.validation.FieldError;
import org.springframework.validation.ObjectError;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;

@Controller
@RequestMapping("/invitations/complete")
public class InvitationCompletionController {

    private static final String FORM_ATTRIBUTE = "invitationCompletionForm";
    private static final String VIEW_NAME = "member/invitation/complete";
    private static final String GENERIC_INVITATION_ERROR =
            "초대를 완료할 수 없습니다. 코드를 확인하거나 관리자에게 재발급을 요청해 주세요.";
    private static final String LOGIN_ID_ERROR =
            "사용할 수 없는 로그인 ID입니다. 다른 로그인 ID를 입력해 주세요.";
    private static final String GENERIC_INPUT_ERROR =
            "입력값을 확인해 주세요.";

    private final ParentInvitationService parentInvitationService;

    public InvitationCompletionController(ParentInvitationService parentInvitationService) {
        this.parentInvitationService = parentInvitationService;
    }

    @GetMapping
    String completionForm(Model model, HttpServletResponse response) {
        SensitiveResponseHeaders.preventCaching(response);
        model.addAttribute(FORM_ATTRIBUTE, new InvitationCompletionForm());
        return VIEW_NAME;
    }

    @PostMapping
    String completeInvitation(
            @Valid @ModelAttribute(FORM_ATTRIBUTE) InvitationCompletionForm form,
            BindingResult bindingResult,
            Model model,
            HttpServletResponse response
    ) {
        SensitiveResponseHeaders.preventCaching(response);

        if (bindingResult.hasErrors()) {
            form.clearSensitiveFields();
            replaceBindingResultWithoutRejectedValues(form, bindingResult, model);
            return VIEW_NAME;
        }

        try {
            parentInvitationService.completeInvitation(
                    form.getInvitationCode(),
                    form.getLoginId(),
                    form.getPassword(),
                    form.getPasswordConfirmation(),
                    form.getPreferredLanguage()
            );
            return "redirect:/login?invitationCompleted";
        } catch (LoginIdUnavailableException exception) {
            model.addAttribute("invitationError", LOGIN_ID_ERROR);
            return VIEW_NAME;
        } catch (InvalidInvitationException exception) {
            model.addAttribute("invitationError", GENERIC_INVITATION_ERROR);
            return VIEW_NAME;
        } catch (InvalidInvitationInputException exception) {
            model.addAttribute("invitationError", GENERIC_INPUT_ERROR);
            return VIEW_NAME;
        } finally {
            form.clearSensitiveFields();
        }
    }

    private static void replaceBindingResultWithoutRejectedValues(
            InvitationCompletionForm form,
            BindingResult original,
            Model model
    ) {
        BeanPropertyBindingResult sanitized =
                new BeanPropertyBindingResult(form, FORM_ATTRIBUTE);

        for (ObjectError error : original.getAllErrors()) {
            if (error instanceof FieldError fieldError) {
                sanitized.addError(new FieldError(
                        FORM_ATTRIBUTE,
                        fieldError.getField(),
                        null,
                        fieldError.isBindingFailure(),
                        fieldError.getCodes(),
                        fieldError.getArguments(),
                        fieldError.getDefaultMessage()
                ));
            } else {
                sanitized.addError(new ObjectError(
                        FORM_ATTRIBUTE,
                        error.getCodes(),
                        error.getArguments(),
                        error.getDefaultMessage()
                ));
            }
        }

        model.addAttribute(
                BindingResult.MODEL_KEY_PREFIX + FORM_ATTRIBUTE,
                sanitized
        );
    }
}
