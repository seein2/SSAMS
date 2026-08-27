package com.ssams.child.application;

public final class UnavailableParentAccountException extends RuntimeException {

    public UnavailableParentAccountException() {
        super("현재 학부모 계정을 사용할 수 없습니다.");
    }
}
