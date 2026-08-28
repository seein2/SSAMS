package com.ssams.account.web;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public final class InvitationCodeForm {

    @NotBlank(message = "{validation.invitationCode.required}")
    @Size(max = 128, message = "{validation.invitationCode.max}")
    private String invitationCode;

    public String getInvitationCode() {
        return invitationCode;
    }

    public void setInvitationCode(String invitationCode) {
        this.invitationCode = invitationCode;
    }

    public void clearSensitiveFields() {
        invitationCode = null;
    }

    @Override
    public String toString() {
        return "InvitationCodeForm{invitationCode=[REDACTED]}";
    }
}
