package com.ssams.child.application;

import com.ssams.child.domain.ChildStatus;

public record ChildScheduleOption(Long id, String name, ChildStatus status) {

    @Override
    public String toString() {
        return "ChildScheduleOption{id=" + id + ", name=[REDACTED], status=" + status + '}';
    }
}
