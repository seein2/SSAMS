package com.ssams.child.application;

import com.ssams.child.domain.SwimLevel;

public record MyChildSummary(Long childId, String name, SwimLevel swimLevel) {

    @Override
    public String toString() {
        return "MyChildSummary{childId=[REDACTED], name=[REDACTED], swimLevel="
                + swimLevel + '}';
    }
}
