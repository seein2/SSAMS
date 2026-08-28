package com.ssams.account.web;

import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import java.nio.charset.StandardCharsets;

public final class InvitationAccountForm {

    private static final int BCRYPT_MAX_PASSWORD_BYTES = 72;

    @NotBlank(message = "{validation.invitationAccount.flowId.required}")
    @Size(max = 128, message = "{validation.invitationAccount.flowId.max}")
    private String flowId;

    @NotBlank(message = "{validation.invitationAccount.loginId.required}")
    @Size(min = 4, max = 50, message = "{validation.invitationAccount.loginId.length}")
    @Pattern(
            regexp = "^[a-z0-9._-]+$",
            message = "{validation.invitationAccount.loginId.pattern}"
    )
    private String loginId;

    @NotBlank(message = "{validation.invitationAccount.password.required}")
    @Size(min = 10, max = 72, message = "{validation.invitationAccount.password.length}")
    private String password;

    @NotBlank(message = "{validation.invitationAccount.passwordConfirmation.required}")
    @Size(max = 72, message = "{validation.invitationAccount.passwordConfirmation.max}")
    private String passwordConfirmation;

    public String getFlowId() {
        return flowId;
    }

    public void setFlowId(String flowId) {
        this.flowId = flowId;
    }

    public String getLoginId() {
        return loginId;
    }

    public void setLoginId(String loginId) {
        this.loginId = loginId;
    }

    public String getPassword() {
        return password;
    }

    public void setPassword(String password) {
        this.password = password;
    }

    public String getPasswordConfirmation() {
        return passwordConfirmation;
    }

    public void setPasswordConfirmation(String passwordConfirmation) {
        this.passwordConfirmation = passwordConfirmation;
    }

    @AssertTrue(message = "{validation.invitationAccount.password.matching}")
    public boolean isPasswordConfirmationMatching() {
        if (password == null || passwordConfirmation == null) {
            return true;
        }
        return password.equals(passwordConfirmation);
    }

    @AssertTrue(message = "{validation.invitationAccount.password.byteLimit}")
    public boolean isPasswordWithinByteLimit() {
        return password == null
                || password.getBytes(StandardCharsets.UTF_8).length <= BCRYPT_MAX_PASSWORD_BYTES;
    }

    @AssertTrue(message = "{validation.invitationAccount.password.codePointLength}")
    public boolean isPasswordCodePointLengthValid() {
        return password == null || password.codePointCount(0, password.length()) >= 10;
    }

    public void clearSensitiveFields() {
        password = null;
        passwordConfirmation = null;
    }

    @Override
    public String toString() {
        return "InvitationAccountForm{flowId=[REDACTED], sensitiveFields=[REDACTED]}";
    }
}
