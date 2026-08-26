package com.ssams.account.web;

import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import java.nio.charset.StandardCharsets;

public final class InvitationAccountForm {

    private static final int BCRYPT_MAX_PASSWORD_BYTES = 72;

    @NotBlank(message = "계정 설정 정보를 확인해 주세요.")
    @Size(max = 128, message = "계정 설정 정보를 확인해 주세요.")
    private String flowId;

    @NotBlank(message = "로그인 ID를 입력해 주세요.")
    @Size(min = 4, max = 50, message = "로그인 ID는 4자 이상 50자 이하로 입력해 주세요.")
    @Pattern(
            regexp = "^[a-z0-9._-]+$",
            message = "로그인 ID는 영문 소문자, 숫자, 마침표, 밑줄, 하이픈만 사용할 수 있습니다."
    )
    private String loginId;

    @NotBlank(message = "비밀번호를 입력해 주세요.")
    @Size(min = 10, max = 72, message = "비밀번호는 10자 이상 72자 이하로 입력해 주세요.")
    private String password;

    @NotBlank(message = "비밀번호 확인을 입력해 주세요.")
    @Size(max = 72, message = "비밀번호 확인은 72자 이하로 입력해 주세요.")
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

    @AssertTrue(message = "비밀번호 확인이 일치하지 않습니다.")
    public boolean isPasswordConfirmationMatching() {
        if (password == null || passwordConfirmation == null) {
            return true;
        }
        return password.equals(passwordConfirmation);
    }

    @AssertTrue(message = "비밀번호는 UTF-8 기준 72바이트 이하로 입력해 주세요.")
    public boolean isPasswordWithinByteLimit() {
        return password == null
                || password.getBytes(StandardCharsets.UTF_8).length <= BCRYPT_MAX_PASSWORD_BYTES;
    }

    @AssertTrue(message = "비밀번호는 문자 기준 10자 이상 입력해 주세요.")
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
