package com.ssams.child.application;

import com.ssams.child.domain.SwimLevel;

import java.util.List;
import java.util.Objects;

public record ParentChildDashboard(
        String selectedChildName,
        SwimLevel selectedChildSwimLevel,
        List<MyChildSummary> selectableChildren
) {

    public ParentChildDashboard {
        selectedChildName = Objects.requireNonNull(
                selectedChildName,
                "selectedChildName must not be null"
        );
        selectedChildSwimLevel = Objects.requireNonNull(
                selectedChildSwimLevel,
                "selectedChildSwimLevel must not be null"
        );
        selectableChildren = List.copyOf(selectableChildren);
    }

    @Override
    public String toString() {
        return "ParentChildDashboard{selectedChildName=[REDACTED], "
                + "selectedChildSwimLevel=" + selectedChildSwimLevel
                + ", selectableChildren=[REDACTED]}";
    }
}
