package com.ssams.account.application;

public class InvalidInvitationException extends RuntimeException {

    private static final String GENERIC_MESSAGE = "초대 정보를 확인해 주세요.";

    public InvalidInvitationException() {
        super(GENERIC_MESSAGE);
    }
}
