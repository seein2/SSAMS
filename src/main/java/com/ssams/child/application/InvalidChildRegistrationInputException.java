package com.ssams.child.application;

public final class InvalidChildRegistrationInputException extends RuntimeException {

    public InvalidChildRegistrationInputException() {
        super("학생 등록 정보를 확인해 주세요.");
    }
}
