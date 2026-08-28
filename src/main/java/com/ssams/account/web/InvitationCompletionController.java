package com.ssams.account.web;

import com.ssams.account.application.InvalidInvitationInputException;
import com.ssams.account.application.InvalidInvitationException;
import com.ssams.account.application.InvitationCompletionGrant;
import com.ssams.account.application.LoginIdUnavailableException;
import com.ssams.account.application.ParentInvitationService;
import com.ssams.global.i18n.LanguageSession;
import com.ssams.global.i18n.LocalizedMessages;
import com.ssams.global.i18n.SupportedLanguage;
import com.ssams.global.web.SensitiveResponseHeaders;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import jakarta.validation.Valid;
import org.springframework.ui.Model;
import org.springframework.stereotype.Controller;
import org.springframework.validation.BeanPropertyBindingResult;
import org.springframework.validation.BindingResult;
import org.springframework.validation.FieldError;
import org.springframework.validation.ObjectError;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

import java.util.Locale;
import java.util.Optional;

@Controller
@RequestMapping("/invitations/complete")
public class InvitationCompletionController {

    public static final String INVITATION_COMPLETION_GRANT_SESSION_ATTRIBUTE = "invitationCompletionGrant";
    private static final String CODE_FORM_ATTRIBUTE = "invitationCodeForm";
    private static final String ACCOUNT_FORM_ATTRIBUTE = "invitationAccountForm";
    private static final String CODE_VIEW_NAME = "account/invitation/complete";
    private static final String ACCOUNT_VIEW_NAME = "account/invitation/account";
    private static final String GENERIC_INVITATION_ERROR = "invitation.error.generic";
    private static final String VERIFICATION_REQUIRED_ERROR =
            "invitation.error.verificationRequired";
    private static final String STALE_ACCOUNT_FORM_ERROR =
            "invitation.error.staleAccountForm";
    private static final String LOGIN_ID_ERROR = "invitation.error.loginIdUnavailable";
    private static final String GENERIC_INPUT_ERROR = "invitation.error.invalidInput";

    private final ParentInvitationService parentInvitationService;
    private final LanguageSession languageSession;
    private final LocalizedMessages localizedMessages;

    public InvitationCompletionController(
            ParentInvitationService parentInvitationService,
            LanguageSession languageSession,
            LocalizedMessages localizedMessages
    ) {
        this.parentInvitationService = parentInvitationService;
        this.languageSession = languageSession;
        this.localizedMessages = localizedMessages;
    }

    @GetMapping
    String verificationForm(
            Model model,
            HttpServletResponse response
    ) {
        SensitiveResponseHeaders.preventCaching(response);
        if (!model.containsAttribute(CODE_FORM_ATTRIBUTE)) {
            model.addAttribute(CODE_FORM_ATTRIBUTE, new InvitationCodeForm());
        }
        return CODE_VIEW_NAME;
    }

    @PostMapping("/verify")
    String verifyInvitation(
            @Valid @ModelAttribute(CODE_FORM_ATTRIBUTE) InvitationCodeForm form,
            BindingResult bindingResult,
            Model model,
            HttpServletRequest request,
            HttpServletResponse response,
            Locale locale
    ) {
        SensitiveResponseHeaders.preventCaching(response);

        if (bindingResult.hasErrors()) {
            form.clearSensitiveFields();
            replaceBindingResultWithoutRejectedValues(
                    form,
                    CODE_FORM_ATTRIBUTE,
                    bindingResult,
                    model
            );
            return CODE_VIEW_NAME;
        }

        try {
            InvitationCompletionGrant grant = parentInvitationService.verifyInvitation(
                    form.getInvitationCode()
            );
            rotateSessionIdAndStoreGrant(request, grant);
            return "redirect:/invitations/complete/account";
        } catch (InvalidInvitationException exception) {
            model.addAttribute("invitationError", message(GENERIC_INVITATION_ERROR, locale));
            return CODE_VIEW_NAME;
        } finally {
            form.clearSensitiveFields();
        }
    }

    @GetMapping("/account")
    String accountForm(
            Model model,
            RedirectAttributes redirectAttributes,
            HttpServletRequest request,
            HttpServletResponse response,
            Locale locale
    ) {
        SensitiveResponseHeaders.preventCaching(response);
        InvitationCompletionGrant grant = getCompletionGrant(request.getSession(false));
        if (!parentInvitationService.isCompletionGrantUsable(grant)) {
            removeCompletionGrantIfCurrent(request.getSession(false), grant);
            redirectAttributes.addFlashAttribute(
                    "invitationError",
                    message(VERIFICATION_REQUIRED_ERROR, locale)
            );
            return "redirect:/invitations/complete";
        }

        if (!model.containsAttribute(ACCOUNT_FORM_ATTRIBUTE)) {
            InvitationAccountForm form = new InvitationAccountForm();
            form.setFlowId(grant.getFlowId());
            model.addAttribute(ACCOUNT_FORM_ATTRIBUTE, form);
        }
        return ACCOUNT_VIEW_NAME;
    }

    @PostMapping("/account")
    String completeInvitation(
            @Valid @ModelAttribute(ACCOUNT_FORM_ATTRIBUTE) InvitationAccountForm form,
            BindingResult bindingResult,
            Model model,
            RedirectAttributes redirectAttributes,
            HttpServletRequest request,
            HttpServletResponse response,
            Locale locale
    ) {
        SensitiveResponseHeaders.preventCaching(response);
        HttpSession session = request.getSession(false);
        InvitationCompletionGrant grant = getCompletionGrant(session);

        if (!parentInvitationService.isCompletionGrantUsable(grant)) {
            form.clearSensitiveFields();
            removeCompletionGrantIfCurrent(session, grant);
            redirectAttributes.addFlashAttribute(
                    "invitationError",
                    message(VERIFICATION_REQUIRED_ERROR, locale)
            );
            return "redirect:/invitations/complete";
        }
        if (!parentInvitationService.matchesCompletionFlow(grant, form.getFlowId())) {
            form.clearSensitiveFields();
            redirectAttributes.addFlashAttribute(
                    "invitationError",
                    message(STALE_ACCOUNT_FORM_ERROR, locale)
            );
            return "redirect:/invitations/complete/account";
        }

        if (bindingResult.hasErrors()) {
            form.clearSensitiveFields();
            replaceBindingResultWithoutRejectedValues(
                    form,
                    ACCOUNT_FORM_ATTRIBUTE,
                    bindingResult,
                    model
            );
            return ACCOUNT_VIEW_NAME;
        }

        try {
            Optional<SupportedLanguage> explicitLanguage =
                    languageSession.explicitSelection(request);
            parentInvitationService.completeInvitation(
                    grant,
                    form.getFlowId(),
                    form.getLoginId(),
                    form.getPassword(),
                    form.getPasswordConfirmation(),
                    explicitLanguage.orElse(null)
            );
            removeCompletionGrantIfCurrent(session, grant);
            languageSession.clearExplicitSelection(session);
            return "redirect:/login?invitationCompleted";
        } catch (LoginIdUnavailableException exception) {
            bindingResult.rejectValue(
                    "loginId",
                    LOGIN_ID_ERROR,
                    message(LOGIN_ID_ERROR, locale)
            );
            return ACCOUNT_VIEW_NAME;
        } catch (InvalidInvitationException exception) {
            removeCompletionGrantIfCurrent(session, grant);
            redirectAttributes.addFlashAttribute(
                    "invitationError",
                    message(GENERIC_INVITATION_ERROR, locale)
            );
            return "redirect:/invitations/complete";
        } catch (InvalidInvitationInputException exception) {
            model.addAttribute("invitationError", message(GENERIC_INPUT_ERROR, locale));
            return ACCOUNT_VIEW_NAME;
        } finally {
            form.clearSensitiveFields();
        }
    }

    @PostMapping("/restart")
    String restartCompletion(
            HttpServletRequest request,
            HttpServletResponse response
    ) {
        SensitiveResponseHeaders.preventCaching(response);
        removeCompletionGrant(request.getSession(false));
        return "redirect:/invitations/complete";
    }

    private static void rotateSessionIdAndStoreGrant(
            HttpServletRequest request,
            InvitationCompletionGrant grant
    ) {
        HttpSession session = request.getSession(true);
        synchronized (session) {
            request.changeSessionId();
            session.setAttribute(INVITATION_COMPLETION_GRANT_SESSION_ATTRIBUTE, grant);
        }
    }

    private static InvitationCompletionGrant getCompletionGrant(HttpSession session) {
        if (session == null) {
            return null;
        }
        synchronized (session) {
            Object attribute = session.getAttribute(
                    INVITATION_COMPLETION_GRANT_SESSION_ATTRIBUTE
            );
            if (attribute instanceof InvitationCompletionGrant grant) {
                return grant;
            }
            session.removeAttribute(INVITATION_COMPLETION_GRANT_SESSION_ATTRIBUTE);
            return null;
        }
    }

    private static void removeCompletionGrant(HttpSession session) {
        if (session != null) {
            synchronized (session) {
                session.removeAttribute(INVITATION_COMPLETION_GRANT_SESSION_ATTRIBUTE);
            }
        }
    }

    /**
     * 이미 처리를 시작한 이전 요청이 그 사이 새로 검증된 다른 grant를 지우지 않게 한다.
     */
    private static void removeCompletionGrantIfCurrent(
            HttpSession session,
            InvitationCompletionGrant expected
    ) {
        if (session == null || expected == null) {
            return;
        }
        synchronized (session) {
            Object current = session.getAttribute(
                    INVITATION_COMPLETION_GRANT_SESSION_ATTRIBUTE
            );
            if (current instanceof InvitationCompletionGrant currentGrant
                    && currentGrant.getFlowId().equals(expected.getFlowId())) {
                session.removeAttribute(INVITATION_COMPLETION_GRANT_SESSION_ATTRIBUTE);
            }
        }
    }

    private static void replaceBindingResultWithoutRejectedValues(
            Object form,
            String formAttribute,
            BindingResult original,
            Model model
    ) {
        BeanPropertyBindingResult sanitized =
                new BeanPropertyBindingResult(form, formAttribute);

        for (ObjectError error : original.getAllErrors()) {
            if (error instanceof FieldError fieldError) {
                sanitized.addError(new FieldError(
                        formAttribute,
                        fieldError.getField(),
                        null,
                        fieldError.isBindingFailure(),
                        fieldError.getCodes(),
                        fieldError.getArguments(),
                        fieldError.getDefaultMessage()
                ));
            } else {
                sanitized.addError(new ObjectError(
                        formAttribute,
                        error.getCodes(),
                        error.getArguments(),
                        error.getDefaultMessage()
                ));
            }
        }

        model.addAttribute(
                BindingResult.MODEL_KEY_PREFIX + formAttribute,
                sanitized
        );
    }

    private String message(String code, Locale locale) {
        return localizedMessages.get(code, locale);
    }
}
