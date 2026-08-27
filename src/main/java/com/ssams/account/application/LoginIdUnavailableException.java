package com.ssams.account.application;

public class LoginIdUnavailableException extends RuntimeException {

    private static final String GENERIC_MESSAGE = "사용할 수 없는 로그인 ID입니다.";

    public LoginIdUnavailableException() {
        super(GENERIC_MESSAGE);
    }
}
