package com.ssams.child.web.admin;

import com.ssams.child.application.ChildRegistrationResult;
import com.ssams.child.application.ChildRegistrationService;
import com.ssams.child.application.InvalidChildRegistrationInputException;
import com.ssams.child.application.InvalidRepresentativeParentException;
import com.ssams.child.application.ParentSelectionOption;
import com.ssams.child.application.ParentSelectionMode;
import com.ssams.child.domain.ChildStatus;
import com.ssams.child.domain.SwimLevel;
import com.ssams.global.i18n.LocalizedMessages;
import com.ssams.global.i18n.SupportedLanguage;
import com.ssams.global.web.SensitiveResponseHeaders;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.validation.BindingResult;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;

@Controller
@RequestMapping("/admin/children")
public class AdminChildRegistrationController {

    private static final String FORM_ATTRIBUTE = "childRegistrationForm";
    private static final String FORM_VIEW = "child/admin/register";
    private static final String RESULT_VIEW = "child/admin/registered";
    private static final String STALE_VIEW = "child/admin/stale";
    private static final String GENERIC_INPUT_ERROR = "child.registration.error.invalid";
    private static final String PARENT_ERROR = "child.registration.error.parentUnavailable";
    private static final String STALE_SUBMISSION_ERROR =
            "child.registration.error.staleSubmission";
    private static final String[] RESULT_VIEW_MESSAGE_KEYS = {
            "child.registered.title",
            "child.registered.heading",
            "child.registered.childSuffix",
            "child.registered.parentSuffix",
            "child.registered.invitationWarning",
            "invitation.code",
            "invitation.copy",
            "invitation.copy.success",
            "invitation.copy.failure",
            "invitation.issued.expiresAt",
            "child.registered.existingParent",
            "child.registered.registerAnother",
            "child.registered.openDetail",
            "child.registered.manageChildren"
    };
    private static final String[] STALE_VIEW_MESSAGE_KEYS = {
            "child.stale.title",
            "child.stale.heading",
            "child.registration.error.staleSubmission",
            "child.stale.openNew",
            "child.management.backToList"
    };
    private static final String SUBMISSION_TOKENS_SESSION_ATTRIBUTE =
            "childRegistrationSubmissionTokens";
    private static final int MAX_OUTSTANDING_SUBMISSION_TOKENS = 8;

    private final ChildRegistrationService childRegistrationService;
    private final LocalizedMessages localizedMessages;

    public AdminChildRegistrationController(
            ChildRegistrationService childRegistrationService,
            LocalizedMessages localizedMessages
    ) {
        this.childRegistrationService = childRegistrationService;
        this.localizedMessages = localizedMessages;
    }

    @GetMapping("/new")
    String registrationForm(
            Model model,
            HttpServletRequest request,
            HttpServletResponse response
    ) {
        SensitiveResponseHeaders.preventCaching(response);
        List<ParentSelectionOption> eligibleParents = childRegistrationService.findEligibleParents();
        if (!model.containsAttribute(FORM_ATTRIBUTE)) {
            ChildRegistrationForm form = new ChildRegistrationForm();
            form.setParentMode(
                    eligibleParents.isEmpty()
                            ? ParentSelectionMode.NEW
                            : ParentSelectionMode.EXISTING
            );
            form.setSubmissionToken(issueSubmissionToken(request.getSession(true)));
            model.addAttribute(FORM_ATTRIBUTE, form);
        }
        addFormOptions(model, eligibleParents);
        return FORM_VIEW;
    }

    @PostMapping
    String register(
            @Valid @ModelAttribute(FORM_ATTRIBUTE) ChildRegistrationForm form,
            BindingResult bindingResult,
            Model model,
            HttpServletRequest request,
            HttpServletResponse response,
            Locale locale
    ) {
        SensitiveResponseHeaders.preventCaching(response);
        if (bindingResult.hasErrors()) {
            replaceSubmissionToken(request.getSession(true), form);
            addFormOptions(model, childRegistrationService.findEligibleParents());
            return FORM_VIEW;
        }

        HttpSession session = request.getSession(false);
        if (!consumeSubmissionToken(session, form.getSubmissionToken())) {
            clearFormModel(model);
            model.addAttribute(
                    "registrationError",
                    message(STALE_SUBMISSION_ERROR, locale)
            );
            addInPlaceMessages(model, STALE_VIEW_MESSAGE_KEYS);
            response.setStatus(HttpStatus.CONFLICT.value());
            return STALE_VIEW;
        }

        try {
            ChildRegistrationResult result = childRegistrationService.register(form.toCommand());
            clearFormModel(model);
            model.addAttribute("registrationResult", result);
            addInPlaceMessages(model, RESULT_VIEW_MESSAGE_KEYS);
            return RESULT_VIEW;
        } catch (InvalidRepresentativeParentException exception) {
            bindingResult.rejectValue(
                    "existingParentId",
                    "parent.unavailable",
                    message(PARENT_ERROR, locale)
            );
        } catch (InvalidChildRegistrationInputException exception) {
            bindingResult.reject(
                    "registration.invalid",
                    message(GENERIC_INPUT_ERROR, locale)
            );
        }

        replaceSubmissionToken(request.getSession(true), form);
        addFormOptions(model, childRegistrationService.findEligibleParents());
        return FORM_VIEW;
    }

    private static void addFormOptions(
            Model model,
            List<ParentSelectionOption> eligibleParents
    ) {
        model.addAttribute("eligibleParents", eligibleParents);
        model.addAttribute("childStatuses", ChildStatus.values());
        model.addAttribute("swimLevels", SwimLevel.values());
    }

    private static void clearFormModel(Model model) {
        model.asMap().remove(FORM_ATTRIBUTE);
        model.asMap().remove(BindingResult.MODEL_KEY_PREFIX + FORM_ATTRIBUTE);
    }

    private static String issueSubmissionToken(HttpSession session) {
        synchronized (session) {
            LinkedHashSet<String> tokens = readSubmissionTokens(session);
            while (tokens.size() >= MAX_OUTSTANDING_SUBMISSION_TOKENS) {
                tokens.remove(tokens.iterator().next());
            }
            String token = UUID.randomUUID().toString();
            tokens.add(token);
            session.setAttribute(SUBMISSION_TOKENS_SESSION_ATTRIBUTE, tokens);
            return token;
        }
    }

    private static boolean consumeSubmissionToken(HttpSession session, String token) {
        if (session == null || token == null || token.length() > 64) {
            return false;
        }
        synchronized (session) {
            LinkedHashSet<String> tokens = readSubmissionTokens(session);
            boolean removed = tokens.remove(token);
            if (tokens.isEmpty()) {
                session.removeAttribute(SUBMISSION_TOKENS_SESSION_ATTRIBUTE);
            } else {
                session.setAttribute(SUBMISSION_TOKENS_SESSION_ATTRIBUTE, tokens);
            }
            return removed;
        }
    }

    private static void replaceSubmissionToken(
            HttpSession session,
            ChildRegistrationForm form
    ) {
        consumeSubmissionToken(session, form.getSubmissionToken());
        form.setSubmissionToken(issueSubmissionToken(session));
    }

    private static LinkedHashSet<String> readSubmissionTokens(HttpSession session) {
        Object attribute = session.getAttribute(SUBMISSION_TOKENS_SESSION_ATTRIBUTE);
        LinkedHashSet<String> tokens = new LinkedHashSet<>();
        if (attribute instanceof Set<?> storedTokens) {
            storedTokens.stream()
                    .filter(String.class::isInstance)
                    .map(String.class::cast)
                    .forEach(tokens::add);
        }
        return tokens;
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
