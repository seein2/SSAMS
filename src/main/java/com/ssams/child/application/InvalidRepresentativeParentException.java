package com.ssams.child.application;

public final class InvalidRepresentativeParentException extends RuntimeException {

    public InvalidRepresentativeParentException() {
        super("선택한 대표 학부모를 사용할 수 없습니다.");
    }
}
