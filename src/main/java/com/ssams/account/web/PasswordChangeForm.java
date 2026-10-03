package com.ssams.account.web;

import com.ssams.account.domain.PasswordPolicy;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public final class PasswordChangeForm {
    @NotBlank(message = "{password.current.required}")
    @Size(max = 72, message = "{password.current.invalid}")
    private String currentPassword;

    @NotBlank(message = "{password.new.required}")
    @Size(max = 72, message = "{password.new.invalid}")
    private String newPassword;

    @NotBlank(message = "{password.confirm.required}")
    @Size(max = 72, message = "{password.new.invalid}")
    private String passwordConfirmation;

    @AssertTrue(message = "{password.new.invalid}")
    public boolean isNewPasswordValid() {
        return newPassword == null || newPassword.isBlank() || PasswordPolicy.isValid(newPassword);
    }

    @AssertTrue(message = "{password.confirm.mismatch}")
    public boolean isPasswordConfirmationMatching() {
        return newPassword == null || passwordConfirmation == null || newPassword.equals(passwordConfirmation);
    }

    public String getCurrentPassword() { return currentPassword; }
    public void setCurrentPassword(String currentPassword) { this.currentPassword = currentPassword; }
    public String getNewPassword() { return newPassword; }
    public void setNewPassword(String newPassword) { this.newPassword = newPassword; }
    public String getPasswordConfirmation() { return passwordConfirmation; }
    public void setPasswordConfirmation(String passwordConfirmation) { this.passwordConfirmation = passwordConfirmation; }

    public void clearSensitiveFields() {
        currentPassword = null;
        newPassword = null;
        passwordConfirmation = null;
    }

    @Override
    public String toString() {
        return "PasswordChangeForm{sensitiveFields=[REDACTED]}";
    }
}
