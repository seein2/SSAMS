package com.ssams.child.application;

public final class ChildManagementNotFoundException extends RuntimeException {

    public ChildManagementNotFoundException() {
        super("요청한 학생을 찾을 수 없습니다.");
    }
}
