package com.ssams.child.application;

public final class ChildDashboardNotFoundException extends RuntimeException {

    public ChildDashboardNotFoundException() {
        super("자녀 대시보드를 찾을 수 없습니다.");
    }
}
