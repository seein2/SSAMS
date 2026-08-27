package com.ssams.child.application;

import com.ssams.child.domain.SwimLevel;

import java.util.List;
import java.util.Objects;

public record ParentChildDashboard(
        ChildDetail child,
        List<MyChildSummary> children
) {

    public ParentChildDashboard {
        child = Objects.requireNonNull(child, "child must not be null");
        children = List.copyOf(children);
    }

    @Override
    public String toString() {
        return "ParentChildDashboard{child=[REDACTED], children=[REDACTED]}";
    }

    public record ChildDetail(String name, SwimLevel swimLevel) {

        @Override
        public String toString() {
            return "ChildDetail{name=[REDACTED], swimLevel=" + swimLevel + '}';
        }
    }
}
