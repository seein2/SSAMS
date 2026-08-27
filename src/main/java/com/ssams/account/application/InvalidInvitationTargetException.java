package com.ssams.account.application;

public class InvalidInvitationTargetException extends RuntimeException {

    private static final String GENERIC_MESSAGE = "초대 관리 대상을 확인해 주세요.";

    public InvalidInvitationTargetException() {
        super(GENERIC_MESSAGE);
    }
}
