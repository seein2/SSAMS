package com.ssams.schedule.application;

import java.time.LocalDate;
import java.util.Objects;

public enum ParticipationLifecycle {
    PLANNED,
    ACTIVE,
    ENDED;

    static ParticipationLifecycle resolve(
            LocalDate startDate,
            LocalDate effectiveEndDate,
            LocalDate today
    ) {
        Objects.requireNonNull(startDate, "startDate must not be null");
        Objects.requireNonNull(today, "today must not be null");
        if (startDate.isAfter(today)) {
            return PLANNED;
        }
        if (effectiveEndDate != null && effectiveEndDate.isBefore(today)) {
            return ENDED;
        }
        return ACTIVE;
    }
}
