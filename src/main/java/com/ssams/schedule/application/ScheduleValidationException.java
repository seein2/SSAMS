package com.ssams.schedule.application;

import java.util.Objects;

public final class ScheduleValidationException extends RuntimeException {

    private final Reason reason;

    public ScheduleValidationException(Reason reason) {
        super(Objects.requireNonNull(reason, "reason must not be null").name());
        this.reason = reason;
    }

    public Reason getReason() {
        return reason;
    }

    public enum Reason {
        INVALID_RULE,
        CHILD_NOT_ACTIVE,
        PARTICIPATION_OUTSIDE_RULE,
        PARTICIPATION_OVERLAP,
        PARTICIPATION_ALREADY_ENDED,
        ENDED_RULE,
        INVALID_EFFECTIVE_DATE,
        SUPERSEDED_RULE,
        TODAY_LESSON_ALREADY_STARTED,
        PARTICIPATION_CONFLICTS_WITH_CHANGED_RULE,
        INVALID_EVENT,
        EVENT_NOT_IN_FUTURE,
        INVALID_EVENT_TARGETS,
        EVENT_ALREADY_STARTED
    }
}
