package com.ssams.child.application;

import com.ssams.child.domain.ChildStatus;

import java.time.Instant;

public record ChildScheduleOption(
        Long id,
        String name,
        ChildStatus status,
        Instant createdAt
) {

    @Override
    public String toString() {
        return "ChildScheduleOption{id=" + id + ", name=[REDACTED], status=" + status + '}';
    }
}
