package com.ssams.account.application;

public class InvalidInvitationInputException extends RuntimeException {

    private static final String GENERIC_MESSAGE = "입력값을 확인해 주세요.";

    public InvalidInvitationInputException() {
        super(GENERIC_MESSAGE);
    }
}
