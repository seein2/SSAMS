package com.ssams.child.application;

public final class InvalidChildUpdateException extends RuntimeException {

    public InvalidChildUpdateException() {
        super("학생 수정 정보를 확인해 주세요.");
    }
}
