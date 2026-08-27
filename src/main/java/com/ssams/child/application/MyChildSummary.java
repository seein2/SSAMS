package com.ssams.child.application;

import com.ssams.child.domain.SwimLevel;

public record MyChildSummary(String name, SwimLevel swimLevel) {

    @Override
    public String toString() {
        return "MyChildSummary{name=[REDACTED], swimLevel=" + swimLevel + '}';
    }
}
