package com.ssams.account.web;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public final class InvitationCodeForm {

    @NotBlank(message = "초대 코드를 입력해 주세요.")
    @Size(max = 128, message = "초대 정보를 확인해 주세요.")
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
