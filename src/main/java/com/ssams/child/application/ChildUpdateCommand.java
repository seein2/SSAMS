package com.ssams.child.application;

import com.ssams.child.domain.ChildStatus;
import com.ssams.child.domain.SwimLevel;

public record ChildUpdateCommand(
        String name,
        ChildStatus status,
        SwimLevel swimLevel,
        String healthNote
) {
    @Override
    public String toString() {
        return "ChildUpdateCommand{name=[REDACTED], status=" + status
                + ", healthNote=[REDACTED], swimLevel=" + swimLevel + '}';
    }
}
